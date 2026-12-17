package app.popcan.stranger;

import android.os.IBinder;
import android.os.Parcel;

import java.nio.charset.StandardCharsets;

final class Attempt {
    private static final String REQUEST = "{\"v\":1,\"id\":\"x\",\"method\":\"auth.status\"}";

    /** What each transaction on the store's binder answers; anything but a SecurityException is a hole. */
    static String all(IBinder store) {
        if (store == null) return "no binder";
        StringBuilder out = new StringBuilder();
        for (int code : new int[] {1, 2, IBinder.INTERFACE_TRANSACTION, IBinder.DUMP_TRANSACTION}) {
            out.append(code == 1 ? "call" : code == 2 ? "other" : code == IBinder.DUMP_TRANSACTION ? "dump" : "interface");
            out.append('=').append(one(store, code)).append(' ');
        }
        return out.toString().trim();
    }

    private static String one(IBinder store, int code) {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            if (code < 3) {
                data.writeInterfaceToken("app.popcan.store.IStore");
                data.writeInt(1);
                data.writeByteArray(REQUEST.getBytes(StandardCharsets.UTF_8));
                data.writeStrongBinder(null);
            }
            boolean handled = store.transact(code, data, reply, 0);
            reply.readException();
            return handled ? "answered" : "unknown";
        } catch (SecurityException e) {
            return "refused";
        } catch (Throwable e) {
            return e.getClass().getSimpleName();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Attempt() {}
}
