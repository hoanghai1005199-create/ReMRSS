package top.zainzh.rearscreen;

import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import androidx.annotation.Keep;
import java.lang.reflect.Method;

/** app_process entry point, run by the shell user through ADB. */
@Keep
public final class AdbTaskStarter {
    public static void main(String[] args) {
        try {
            String packageName = args[0];
            int ownerUid = Integer.parseInt(args[1]);
            Looper.prepareMainLooper();
            Class<?> thread = Class.forName("android.app.ActivityThread");
            thread.getMethod("systemMain").invoke(null);
            TaskService service = new TaskService(ownerUid);
            RearAppFreezeGuard.recoverStale();
            IBinder app = send(packageName, args[2], service);
            if (app == null) System.exit(1);
            app.linkToDeath(() -> { service.closeSessions(); System.exit(0); }, 0);
            Looper.loop();
        } catch (Throwable error) {
            android.util.Log.e("AdbTaskStarter", "start_failed", error);
        }
        System.exit(1);
    }

    /** Hidden API call, as a plain app_process has no application record for ContentResolver. */
    private static IBinder send(String packageName, String token, IBinder service) throws Exception {
        String authority = packageName + ".adbbinder";
        Object activity = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Method acquire = find(Class.forName("android.app.IActivityManager"), "getContentProviderExternal", 4);
        Object holder = acquire.invoke(activity, authority, 0, new Binder(), "remrss-adb");
        if (holder == null) return null;
        Object provider = holder.getClass().getField("provider").get(holder);
        Bundle extras = new Bundle();
        extras.putBinder("binder", service);
        AttributionSource source = new AttributionSource.Builder(android.os.Process.myUid())
                .setPackageName("com.android.shell").build();
        Method call = find(Class.forName("android.content.IContentProvider"), "call", 5);
        Bundle reply = (Bundle) call.invoke(provider, source, authority, "binder", token, extras);
        return reply == null ? null : reply.getBinder("app");
    }

    private static Method find(Class<?> type, String name, int parameters) throws NoSuchMethodException {
        for (Method method : type.getMethods())
            if (method.getName().equals(name) && method.getParameterCount() == parameters) return method;
        throw new NoSuchMethodException(name);
    }
}
