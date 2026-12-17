package app.popcan.stranger;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;

import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Test only: an app that has no business with the store. */
public class StrangerProvider extends ContentProvider {
    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        long identity = Binder.clearCallingIdentity();
        try {
            out.putString("r", run(method));
        } catch (Throwable e) {
            out.putString("r", e.getClass().getSimpleName());
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
        return out;
    }

    private String run(String method) throws Exception {
        Context context = getContext();
        switch (method) {
            case "bind": {
                CountDownLatch connected = new CountDownLatch(1);
                IBinder[] got = new IBinder[1];
                ServiceConnection connection = new ServiceConnection() {
                    @Override
                    public void onServiceConnected(ComponentName name, IBinder service) {
                        got[0] = service;
                        connected.countDown();
                    }

                    @Override public void onServiceDisconnected(ComponentName name) {}
                };
                Intent intent = new Intent().setComponent(new ComponentName("app.popcan.store", "app.popcan.store.StoreService"));
                if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return "not found";
                boolean up = connected.await(20, TimeUnit.SECONDS);
                String result = up ? "bound " + Attempt.all(got[0]) : "timeout";
                context.unbindService(connection);
                return result;
            }
            case "transact": {
                Bundle given = context.getContentResolver().call(Uri.parse("content://app.popcan.device.smoke"), "binder", null, null);
                return Attempt.all(given.getBinder("binder"));
            }
            case "signatures": {
                StringBuilder out = new StringBuilder();
                PackageManager pm = context.getPackageManager();
                for (PackageInfo info : pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES))) {
                    PackageInfo modern = pm.getPackageInfo(info.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
                    out.append(info.packageName).append('=').append(digest(info.signatures)).append('/')
                            .append(digest(modern.signingInfo == null ? null : modern.signingInfo.getApkContentsSigners())).append(' ');
                }
                return out.toString().trim();
            }
            default: return "unknown method";
        }
    }

    private static String digest(Signature[] signatures) throws Exception {
        if (signatures == null || signatures.length == 0) return "none";
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray())) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
