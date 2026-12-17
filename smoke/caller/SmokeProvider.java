package app.popcan.device;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Base64;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONObject;

/** Test only: lets root drive the store as the system app does. Never part of a release. */
public class SmokeProvider extends ContentProvider {
    private static final String STORE = "app.popcan.store";
    private static final String[] OPT_IN = {STORE, "com.google.android.gms", "com.android.vending"};

    private final JSONArray events = new JSONArray();
    private volatile IBinder store;
    private volatile PendingIntent screen;
    private ServiceConnection connection;

    private final Binder listener = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code != 1) return false;
            data.enforceInterface("app.popcan.store.IStoreEvents");
            byte[] body = data.createByteArray();
            try {
                JSONObject event = new JSONObject(new String(body, StandardCharsets.UTF_8));
                event.put("at", SystemClock.elapsedRealtime()).put("uid", getCallingUid()).put("oneway", (flags & 1) != 0);
                synchronized (events) {
                    events.put(event);
                }
            } catch (org.json.JSONException e) {
                return false;
            }
            return true;
        }
    };

    @Override
    public boolean onCreate() {
        File seen = new File(getContext().createDeviceProtectedStorageContext().getFilesDir(), "smoke-first-boot");
        if (!seen.exists()) {
            PackageManager pm = getContext().getPackageManager();
            for (String name : OPT_IN) {
                pm.setApplicationEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0);
            }
            seen.getParentFile().mkdirs();
            try {
                seen.createNewFile();
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        Bundle out = new Bundle();
        if (method.equals("binder")) {
            out.putBinder("binder", store);
            return out;
        }
        if (uid != 0) throw new SecurityException("root only");
        long identity = Binder.clearCallingIdentity();
        JSONObject result;
        try {
            JSONObject in = arg == null ? new JSONObject()
                    : new JSONObject(new String(Base64.decode(arg, Base64.DEFAULT), StandardCharsets.UTF_8));
            result = run(method, in);
        } catch (Throwable e) {
            result = new JSONObject();
            try {
                result.put("exception", e.toString());
            } catch (org.json.JSONException ignored) {
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
        out.putString("r", Base64.encodeToString(result.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        return out;
    }

    private JSONObject run(String method, JSONObject in) throws Exception {
        switch (method) {
            case "bind": return bind();
            case "unbind": return unbind();
            case "call": return call(in);
            case "show": return show();
            case "install": return install(in);
            case "events":
                synchronized (events) {
                    JSONObject out = new JSONObject().put("events", new JSONArray(events.toString()));
                    while (events.length() > 0) events.remove(0);
                    return out;
                }
            default: throw new IllegalArgumentException(method);
        }
    }

    private synchronized JSONObject bind() throws Exception {
        if (connection != null) throw new IllegalStateException("already bound");
        CountDownLatch connected = new CountDownLatch(1);
        ServiceConnection next = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                store = service;
                connected.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                store = null;
            }
        };
        Intent intent = new Intent().setComponent(new ComponentName(STORE, STORE + ".StoreService"));
        boolean accepted = getContext().bindService(intent, next, Context.BIND_AUTO_CREATE);
        boolean up = accepted && connected.await(30, TimeUnit.SECONDS);
        if (up) connection = next; else getContext().unbindService(next);
        return new JSONObject().put("accepted", accepted).put("connected", up);
    }

    private synchronized JSONObject unbind() throws Exception {
        if (connection == null) throw new IllegalStateException("not bound");
        getContext().unbindService(connection);
        connection = null;
        store = null;
        return new JSONObject();
    }

    private JSONObject call(JSONObject in) throws Exception {
        JSONObject out = new JSONObject();
        long from = SystemClock.elapsedRealtime();
        try (ParcelFileDescriptor file = transact(in.getString("request"), in.optInt("version", 1), out)) {
            out.put("millis", SystemClock.elapsedRealtime() - from);
            if (file != null) {
                out.put("sha256", copy(new ParcelFileDescriptor.AutoCloseInputStream(file.dup()), OutputStream.nullOutputStream()));
                boolean writable;
                try {
                    writable = android.system.Os.write(file.getFileDescriptor(), new byte[1], 0, 1) == 1;
                } catch (android.system.ErrnoException e) {
                    writable = false;
                }
                out.put("writable", writable);
            }
        }
        return out;
    }

    private ParcelFileDescriptor transact(String request, int version, JSONObject out) throws Exception {
        IBinder target = store;
        if (target == null) throw new IllegalStateException("not bound");
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("app.popcan.store.IStore");
            data.writeInt(version);
            data.writeByteArray(request.getBytes(StandardCharsets.UTF_8));
            data.writeStrongBinder(listener);
            if (!target.transact(1, data, reply, 0)) throw new IllegalStateException("not handled");
            reply.readException();
            out.put("response", new JSONObject(new String(reply.createByteArray(), StandardCharsets.UTF_8)));
            PendingIntent next = reply.readTypedObject(PendingIntent.CREATOR);
            if (next != null) screen = next;
            out.put("screen", next != null);
            return reply.readTypedObject(ParcelFileDescriptor.CREATOR);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private JSONObject show() throws Exception {
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(0);
        options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS);
        screen.send(getContext(), 0, null, null, null, null, options.toBundle());
        return new JSONObject().put("creator", screen.getCreatorPackage());
    }

    private JSONObject install(JSONObject in) throws Exception {
        Context context = getContext();
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(in.getString("package"));
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        JSONArray hashes = new JSONArray();
        String action = "app.popcan.device.SMOKE_INSTALLED";
        SynchronousQueue<Intent> done = new SynchronousQueue<>();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                new Thread(() -> {
                    try {
                        done.offer(i, 5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                }).start();
            }
        };
        context.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            int count = in.getInt("files");
            for (int i = 0; i < count; i++) {
                JSONObject request = new JSONObject().put("v", 1).put("id", "open" + i).put("method", "download.open")
                        .put("params", new JSONObject().put("download", in.getString("download")).put("file", i));
                JSONObject answer = new JSONObject();
                try (ParcelFileDescriptor file = transact(request.toString(), 1, answer);
                     OutputStream to = session.openWrite(i + ".apk", 0, file.getStatSize())) {
                    hashes.put(copy(new ParcelFileDescriptor.AutoCloseInputStream(file.dup()), to));
                    session.fsync(to);
                }
            }
            session.commit(PendingIntent.getBroadcast(context, id, new Intent(action).setPackage(context.getPackageName()),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
            Intent status = done.poll(120, TimeUnit.SECONDS);
            return new JSONObject().put("sha256", hashes)
                    .put("status", status == null ? -100 : status.getIntExtra(PackageInstaller.EXTRA_STATUS, -101))
                    .put("message", status == null ? "no answer" : status.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        } finally {
            context.unregisterReceiver(receiver);
        }
    }

    private static String copy(InputStream from, OutputStream to) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = from) {
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
                to.write(buffer, 0, n);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
