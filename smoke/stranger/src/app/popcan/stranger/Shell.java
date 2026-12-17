package app.popcan.stranger;

import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;

import java.lang.reflect.Method;

/** Test only: the same attempt from a process of the shell or root, started with app_process. */
public final class Shell {
    public static void main(String[] args) throws Exception {
        Object manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Class<?> api = Class.forName("android.app.IActivityManager");
        Object holder = api.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(manager, "app.popcan.device.smoke", 0, new Binder(), "smoke");
        Object provider = holder.getClass().getField("provider").get(holder);
        Method call = Class.forName("android.content.IContentProvider")
                .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class);
        AttributionSource self = new AttributionSource.Builder(Process.myUid()).setPackageName(Process.myUid() == 0 ? "root" : "com.android.shell").build();
        Bundle given = (Bundle) call.invoke(provider, self, "app.popcan.device.smoke", "binder", null, null);
        System.out.println("uid " + Process.myUid() + " " + Attempt.all(given.getBinder("binder")));
        System.exit(0);
    }
}
