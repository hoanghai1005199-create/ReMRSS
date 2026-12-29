package top.zainzh.rearscreen;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import io.github.muntashirakon.adb.AdbStream;
import java.io.InputStream;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Starts TaskService as the shell user through Wireless debugging; no Shizuku needed. */
final class AdbBackend implements PrivilegeBackend {
    private static final String TAG = "AdbBackend";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, ServiceConnection> PENDING = new ConcurrentHashMap<>();
    private static final Map<ServiceConnection, IBinder> CONNECTED = new ConcurrentHashMap<>();
    /** The remote process exits when this dies together with the app process. */
    private static final IBinder APP_TOKEN = new Binder();
    private static volatile boolean connected;
    private final Context context;

    AdbBackend(Context context) { this.context = context.getApplicationContext(); }

    public State availability() { return connected ? State.READY : State.NEEDS_AUTHORIZATION; }

    public void prepare(boolean allowRequest, Prepared callback) {
        WORKER.execute(() -> {
            try {
                AdbManager adb = AdbManager.get(context);
                if (!adb.isConnected()) adb.autoConnect(context, 8000L);
                connected = adb.isConnected();
            } catch (Throwable error) {
                connected = false;
                Log.w(TAG, "adb_connect_failed", error);
            }
            State result = availability();
            MAIN.post(() -> callback.complete(result));
        });
    }

    public void bind(ServiceConnection connection) {
        String token = UUID.randomUUID().toString();
        PENDING.values().remove(connection);
        PENDING.put(token, connection);
        WORKER.execute(() -> {
            try {
                String apk = context.getApplicationInfo().sourceDir;
                String command = "CLASSPATH='" + apk + "' setsid app_process /system/bin "
                        + "top.zainzh.rearscreen.AdbTaskStarter " + context.getPackageName() + " "
                        + android.os.Process.myUid() + " " + token + " </dev/null >/dev/null 2>&1 & echo started";
                try (AdbStream stream = AdbManager.get(context).openStream("shell:" + command);
                     InputStream input = stream.openInputStream()) {
                    input.read(new byte[64]);
                }
            } catch (Throwable error) {
                connected = false;
                Log.w(TAG, "adb_start_failed", error);
            }
        });
    }

    public void unbind(ServiceConnection connection) {
        PENDING.values().remove(connection);
        IBinder binder = CONNECTED.remove(connection);
        if (binder == null) return;
        WORKER.execute(() -> {
            try { ITaskService.Stub.asInterface(binder).destroy(); }
            catch (Exception expected) { /* the remote process exits during the call */ }
        });
    }

    /** Called by AdbBinderProvider. Returns the app token, or null for an unknown or stale launch. */
    static IBinder deliver(Context context, String token, IBinder binder) {
        ServiceConnection connection = token == null ? null : PENDING.remove(token);
        if (connection == null || binder == null) return null;
        ComponentName name = new ComponentName(context.getPackageName(), TaskService.class.getName());
        CONNECTED.put(connection, binder);
        try {
            binder.linkToDeath(() -> MAIN.post(() -> {
                if (CONNECTED.remove(connection, binder)) connection.onServiceDisconnected(name);
            }), 0);
        } catch (android.os.RemoteException dead) {
            CONNECTED.remove(connection);
            return null;
        }
        MAIN.post(() -> {
            if (CONNECTED.get(connection) == binder) connection.onServiceConnected(name, binder);
        });
        return APP_TOKEN;
    }
}
