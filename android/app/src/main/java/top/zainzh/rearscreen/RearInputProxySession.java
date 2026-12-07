package top.zainzh.rearscreen;

import android.content.Context;
import android.os.Binder;
import android.util.Log;
import org.json.JSONObject;
import java.io.File;
import java.util.concurrent.*;
import top.zainzh.rearscreen.lab.InputRouting;
import top.zainzh.rearscreen.lab.LabCompatibilityOverrides;
import top.zainzh.rearscreen.lab.LabCompatibilityOverridesRuntime;

/** App-side lease owner. Each cast gets a distinct binder and session ID. */
public final class RearInputProxySession implements AutoCloseable {
    public static final String PREFS = "input_proxy_prototype";
    public static boolean enabled(Context context) {
        boolean automatic = BuildConfig.INPUT_PROXY_PROTOTYPE && context.getSharedPreferences(PREFS, 0).getBoolean("enabled", false);
        if (BuildConfig.LAB_DIAGNOSTICS) {
            return LabCompatibilityOverrides.resolveInputRouting(LabCompatibilityOverridesRuntime.current(context),
                    automatic ? InputRouting.INPUT_PROXY : InputRouting.DIRECT_TOUCH) == InputRouting.INPUT_PROXY;
        }
        return automatic;
    }
    public static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, 0).edit().putBoolean("enabled", enabled && BuildConfig.INPUT_PROXY_PROTOTYPE).apply();
    }
    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> heartbeat;
    private final Binder owner = new Binder();
    private final ITaskService service;
    private volatile boolean closed;
    private String id;
    public RearInputProxySession(Context context, ITaskService service, int task) {
        this.service = service;
        String path = new File(context.getApplicationInfo().nativeLibraryDir, RearInputProxy.READER_LIBRARY).getPath();
        worker.execute(() -> {
            try {
                if (closed) return;
                long waitTimeoutMs = BuildConfig.LAB_DIAGNOSTICS
                        ? LabCompatibilityOverrides.resolveVerificationTimeout(
                                LabCompatibilityOverridesRuntime.current(context), 3500L)
                        : 3500L;
                long deadline = android.os.SystemClock.uptimeMillis() + waitTimeoutMs;
                while (!closed && !service.isTaskOnDisplay(task, RearDisplay.requireId()) && android.os.SystemClock.uptimeMillis() < deadline)
                    Thread.sleep(100);
                if (closed) return;
                id = new JSONObject(service.startRearInputProxy(path, task, owner)).getString("id");
                if (closed) service.stopRearInputProxy(id);
            } catch (Exception e) { Log.e("RearInputProxy", "start_failed", e); close(); }
        });
        heartbeat = worker.scheduleAtFixedRate(() -> {
            try { if (!closed && id != null && !service.renewRearInputProxyLease(id)) close(); }
            catch (Exception e) { Log.w("RearInputProxy", "lease_lost", e); close(); }
        }, 1000, 1000, TimeUnit.MILLISECONDS);
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        // Queued after start: a late start can only stop its own session.
        worker.execute(() -> { try { if (id != null) service.stopRearInputProxy(id); } catch (Exception ignored) { } });
        if (heartbeat != null) heartbeat.cancel(false);
    }
}
