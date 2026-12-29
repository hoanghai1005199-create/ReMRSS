package top.zainzh.rearscreen;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONObject;
import top.zainzh.rearscreen.platform.RearCapabilityCore;
import top.zainzh.rearscreen.lab.LabCompatibilityOverrides;
import top.zainzh.rearscreen.lab.LabCompatibilityOverridesRuntime;
import top.zainzh.rearscreen.lab.PrivilegeBackendChoice;

import rikka.shizuku.Shizuku;

/** One selected privileged connection shared by all consumers in this app process. */
public final class TaskServiceManager {
    private static final String TAG = "TaskServiceManager";
    private static volatile String lastConnectionEvent = "not_requested";
    static String diagnostics() { return "mode=" + INSTANCE.mode + " state=" + INSTANCE.state + " " + lastConnectionEvent; }
    private static final TaskServiceManager INSTANCE = new TaskServiceManager();
    private static final long BIND_TIMEOUT_MS = 5000;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<ServiceConnection, String> consumers = new LinkedHashMap<>();
    private final Runnable retry = this::connect;
    private final Runnable bindTimeout = () -> disconnect("bind_timeout");
    private volatile Context context;
    private PrivilegeBackend backend;
    private volatile PrivilegeMode mode = PrivilegeMode.SHIZUKU;
    private volatile PrivilegeBackend.State state = PrivilegeBackend.State.DISCONNECTED;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "privilege-switch"); t.setDaemon(true); return t; });
    private int failures;
    private volatile long switchSequence;
    private ComponentName component;
    private ServiceConnection remoteConnection;
    private volatile IBinder binder;
    private IBinder.DeathRecipient deathRecipient;
    private boolean binding;
    private long generation;
    private long bindStartedAt;
    private String connectionOperationId;

    public static void acquire(Context context, ServiceConnection consumer) {
        INSTANCE.onMain(() -> INSTANCE.add(context, consumer));
    }

    public static void release(ServiceConnection consumer) {
        INSTANCE.onMain(() -> INSTANCE.remove(consumer));
    }

    private void onMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run();
        else handler.post(action);
    }

    private synchronized void initialize(Context supplied) {
        if (context != null) return;
        context = supplied.getApplicationContext();
        mode = preferredMode(context);
        component = new ComponentName(context.getPackageName(), TaskService.class.getName());
        backend = createBackend();
        Shizuku.addBinderReceivedListenerSticky(() -> onMain(() -> { if (mode == PrivilegeMode.SHIZUKU) connect(); }));
        Shizuku.addBinderDeadListener(() -> onMain(() -> { if (mode == PrivilegeMode.SHIZUKU) disconnect("shizuku_died"); }));
        Shizuku.addRequestPermissionResultListener((request, result) -> onMain(() -> { if (mode == PrivilegeMode.SHIZUKU) connect(); }));
    }

    private PrivilegeBackend createBackend() {
        if (mode == PrivilegeMode.ADB) return new AdbBackend(context);
        return mode == PrivilegeMode.ROOT ? new RootBackend(context) : new ShizukuBackend(context.getPackageName());
    }

    private PrivilegeMode preferredMode(Context context) {
        PrivilegeMode automatic = PrivilegeMode.read(context);
        if (BuildConfig.LAB_DIAGNOSTICS && automatic != PrivilegeMode.ADB) {
            boolean shizukuAvailable = new ShizukuBackend(context.getPackageName()).availability() == PrivilegeBackend.State.READY;
            boolean rootAvailable = new RootBackend(context).availability() == PrivilegeBackend.State.READY;
            PrivilegeBackendChoice resolved = LabCompatibilityOverrides.resolvePrivilegeBackend(
                    LabCompatibilityOverridesRuntime.current(context),
                    automatic == PrivilegeMode.ROOT ? PrivilegeBackendChoice.ROOT : PrivilegeBackendChoice.SHIZUKU,
                    shizukuAvailable, rootAvailable);
            return resolved == PrivilegeBackendChoice.ROOT ? PrivilegeMode.ROOT : PrivilegeMode.SHIZUKU;
        }
        return automatic;
    }

    private long bindTimeoutMs() {
        if (BuildConfig.LAB_DIAGNOSTICS && context != null) {
            return LabCompatibilityOverrides.resolveVerificationTimeout(
                    LabCompatibilityOverridesRuntime.current(context), BIND_TIMEOUT_MS);
        }
        return BIND_TIMEOUT_MS;
    }

    public static void applyLabOverridesIfEnabled(Context context) {
        if (!BuildConfig.LAB_DIAGNOSTICS || context == null) return;
        INSTANCE.onMain(() -> INSTANCE.applyLabOverrides(context));
    }

    private void applyLabOverrides(Context supplied) {
        initialize(supplied);
        RearDisplay.invalidateSelectionCache();
        syncLabOverridesToShell();
        PrivilegeMode requested = preferredMode(context);
        if (requested != mode) {
            changeMode(context, requested, error -> {
                if (error == null) syncLabOverridesToShell();
            }, false);
        }
    }

    private void syncLabOverridesToShell() {
        if (!BuildConfig.LAB_DIAGNOSTICS || context == null) return;
        ITaskService service = peekConnectedService();
        if (service == null) return;
        try {
            LabCompatibilityOverrides overrides = LabCompatibilityOverridesRuntime.current(context);
            String payload = new JSONObject()
                    .put("forcedRearDisplayId", overrides.getForcedRearDisplayId() == null
                            ? JSONObject.NULL : overrides.getForcedRearDisplayId())
                    .put("forcedTouchDevicePath", overrides.getForcedTouchDevicePath() == null
                            ? JSONObject.NULL : overrides.getForcedTouchDevicePath())
                    .put("inputRoutingOverride", overrides.getInputRoutingOverride().name())
                    .put("verificationTimeoutMultiplier", overrides.getVerificationTimeoutMultiplier())
                    .toString();
            String encoded = android.util.Base64.encodeToString(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    android.util.Base64.NO_WRAP);
            String command = "printf '%s' '" + encoded + "' | base64 -d > "
                    + top.zainzh.rearscreen.lab.LabShellOverrides.FILE_PATH + " && chmod 644 "
                    + top.zainzh.rearscreen.lab.LabShellOverrides.FILE_PATH;
            if (!service.executeShellCommand(command) || !isConnectedServiceCurrent(service))
                Log.w(TAG, "lab_override_shell_sync_failed");
        } catch (Exception unavailable) {
            Log.w(TAG, "lab_override_shell_sync_failed type=" + unavailable.getClass().getSimpleName());
        }
    }

    public static boolean isRoot(Context context) {
        if (!BuildConfig.LAB_DIAGNOSTICS) return PrivilegeMode.read(context) == PrivilegeMode.ROOT;
        INSTANCE.initialize(context);
        return INSTANCE.mode == PrivilegeMode.ROOT;
    }

    /** Debug DUMP-protected peek only: never initializes, binds, reconnects, or changes privilege state. */
    static ITaskService peekConnectedServiceForDebug() {
        if (!BuildConfig.DEBUG) return null;
        IBinder connected = INSTANCE.binder;
        return connected != null && connected.isBinderAlive() ? ITaskService.Stub.asInterface(connected) : null;
    }

    /** The stock tap may only use the binding held by the already prepared rear host. */
    static ITaskService peekConnectedServiceForWallpaper() {
        return peekConnectedService();
    }

    /** Check the selected backend's live binding and authorization without acquiring a service. */
    static boolean hasAuthorizedService(Context context) {
        // READY alone can mean the backend could bind, not that it is currently bound.
        return peekConnectedService() != null && state(context) == PrivilegeBackend.State.READY;
    }

    /** Read the existing privileged display inventory without acquiring a service or a lease. */
    public static String readConnectedRearDisplayState() {
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        try {
            String state = service.getRearDisplayState();
            return isConnectedServiceCurrent(service) ? state : null;
        } catch (android.os.RemoteException unavailable) {
            return null;
        }
    }

    /** Read-only bridge for lab diagnostics; never binds, requests authorization, or accepts arbitrary shell. */
    public static boolean isConnectedForLab() {
        return peekConnectedService() != null;
    }

    public static String readCompatibilityDiagnosticsForLab() {
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        try {
            String result = service.getCompatibilityDiagnostics();
            return isConnectedServiceCurrent(service) ? result : null;
        } catch (RemoteException unavailable) {
            return null;
        }
    }

    public static String readRearPhysicalDisplayIdForLab() {
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        try {
            String result = service.getRearPhysicalDisplayId();
            return isConnectedServiceCurrent(service) ? result : null;
        } catch (RemoteException unavailable) {
            return null;
        }
    }

    public static String readRearCastViewportForLab() {
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        try {
            String result = service.getRearCastViewport();
            return isConnectedServiceCurrent(service) ? result : null;
        } catch (RemoteException unavailable) {
            return null;
        }
    }

    public static String runReadOnlyShellForLab(String command) {
        if (!"dumpsys display".equals(command)
                && !"dumpsys window displays".equals(command)
                && !"dumpsys input".equals(command)
                && !"getevent -pl".equals(command)
                && !"cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER".equals(command)) {
            throw new IllegalArgumentException("Unsupported lab probe command");
        }
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        try {
            String result = service.executeShellCommandWithResult(command);
            return isConnectedServiceCurrent(service) ? result : null;
        } catch (RemoteException unavailable) {
            return null;
        }
    }

    /** Execute only the two reversible formal-release package state changes used by lab isolation. */
    public static boolean setFormalReleaseEnabledForLab(boolean enabled) {
        String command = enabled
                ? "pm enable top.zainzh.rearscreen"
                : "pm disable-user --user 0 top.zainzh.rearscreen";
        ITaskService service = peekConnectedService();
        if (service == null) return false;
        try {
            boolean succeeded = service.executeShellCommand(command);
            return succeeded && isConnectedServiceCurrent(service);
        } catch (RemoteException unavailable) {
            return false;
        }
    }

    /** Read-only time-windowed logcat snapshot strictly for bounded lab session capture. */
    public static String readWindowedLogcatForLab(long startedAtMs) {
        if (!BuildConfig.LAB_DIAGNOSTICS) return null;
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        long epochSeconds = Math.max(0L, startedAtMs / 1000L);
        String command = "logcat --pid=" + android.os.Process.myPid() + " -d -v epoch -T " + epochSeconds + ".000";
        try {
            String result = service.executeShellCommandWithResult(command);
            return isConnectedServiceCurrent(service) ? result : null;
        } catch (RemoteException unavailable) {
            return null;
        }
    }

    /** Captures one optional PNG screenshot from the rear display strictly during lab session capture. */
    public static byte[] captureRearScreenshotPngForLab() {
        if (!BuildConfig.LAB_DIAGNOSTICS) return null;
        ITaskService service = peekConnectedService();
        if (service == null) return null;
        android.os.ParcelFileDescriptor pfd = null;
        try {
            int[] metadata = new int[3];
            pfd = service.captureRearScreenshot(metadata);
            if (pfd == null || !isConnectedServiceCurrent(service)) return null;
            try (java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd);
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                pfd = null; // closed by AutoCloseInputStream
                byte[] buffer = new byte[8192];
                int read;
                int total = 0;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > 4 * 1024 * 1024) return null;
                    out.write(buffer, 0, read);
                }
                return out.size() > 0 ? out.toByteArray() : null;
            }
        } catch (Exception unavailable) {
            return null;
        } finally {
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static ITaskService peekConnectedService() {
        IBinder connected = INSTANCE.binder;
        if (connected == null) return null;
        ITaskService remote = ITaskService.Stub.asInterface(connected);
        return isConnectedServiceCurrent(remote) ? remote : null;
    }

    /** Read-only identity check used by controlled host handoffs to reject replaced service binders. */
    static boolean isConnectedServiceCurrent(ITaskService candidate) {
        if (candidate == null) return false;
        IBinder candidateBinder;
        try { candidateBinder = candidate.asBinder(); }
        catch (RuntimeException unavailable) { return false; }
        IBinder connected = INSTANCE.binder;
        return candidateBinder != null && candidateBinder == connected
                && candidateBinder.isBinderAlive() && INSTANCE.state == PrivilegeBackend.State.READY;
    }

    /** The transport observed by the current binding, not the persisted backend preference. */
    static FailureDiagnostics.PrivilegeBackend connectedBackend(ITaskService candidate) {
        if (!isConnectedServiceCurrent(candidate)) return null;
        return INSTANCE.transportKind();
    }

    static PrivilegeBackend.State state(Context context) {
        INSTANCE.initialize(context);
        PrivilegeBackend.State current = INSTANCE.state;
        if (current == PrivilegeBackend.State.SWITCHING) return current;
        boolean shizuku = INSTANCE.mode == PrivilegeMode.SHIZUKU;
        if (shizuku) {
            PrivilegeBackend.State available = INSTANCE.backend.availability();
            if (available != PrivilegeBackend.State.READY) return available;
        }
        if (current == PrivilegeBackend.State.AUTHORIZING || current == PrivilegeBackend.State.BINDING) return current;
        if (INSTANCE.binder != null && INSTANCE.binder.isBinderAlive()) return PrivilegeBackend.State.READY;
        if (shizuku) return PrivilegeBackend.State.READY;
        // A still-authorized root shell can rebind after the last owner leaves.
        // A past grant stored in app preferences cannot prove the current manager grant.
        if (current == PrivilegeBackend.State.DISCONNECTED || current == PrivilegeBackend.State.NEEDS_AUTHORIZATION)
            return INSTANCE.backend.availability();
        return current;
    }
    static boolean canConnect(Context context) {
        PrivilegeBackend.State value = state(context);
        return value == PrivilegeBackend.State.READY || value == PrivilegeBackend.State.BINDING
                || value == PrivilegeBackend.State.AUTHORIZING;
    }

    /** Internal host status for non-blocking capability queries; never exposed to the Mod SDK. */
    public static String connectionStateName(Context context) { return state(context).name(); }

    static void requestConnection(Context context) {
        INSTANCE.onMain(() -> { INSTANCE.initialize(context); INSTANCE.failures = 0; INSTANCE.connect(true); });
    }

    static void switchMode(Context context, PrivilegeMode next, Consumer<String> completion) {
        INSTANCE.onMain(() -> INSTANCE.changeMode(context, next, completion, true));
    }
    private void changeMode(Context supplied, PrivilegeMode next, Consumer<String> completion) {
        changeMode(supplied, next, completion, true);
    }
    private void changeMode(Context supplied, PrivilegeMode next, Consumer<String> completion, boolean persistChoice) {
        initialize(supplied);
        if (next == mode) { completion.accept(null); return; }
        if (!PrivilegeOperations.beginSwitch()) { completion.accept("busy"); return; }
        PrivilegeBackend.State previous = state;
        state = PrivilegeBackend.State.SWITCHING;
        IBinder old = binder;
        boolean localBusy = ScreenRecordService.isRunning() || RearScreenKeeperService.isRunning()
                || RearCapabilityCore.hasActiveSceneSessions();
        for (String owner : consumers.values()) {
            if (owner.contains("VirtualRearHostActivity")) localBusy = true;
        }
        final boolean busy = localBusy;
        long sequence = ++switchSequence;
        handler.postDelayed(() -> {
            if (sequence != switchSequence || state != PrivilegeBackend.State.SWITCHING) return;
            ++switchSequence;
            state = binder != null && binder.isBinderAlive() ? previous : PrivilegeBackend.State.DISCONNECTED;
            PrivilegeOperations.endSwitch();
            completion.accept("failed");
        }, 8000);
        worker.execute(() -> {
            String error = null;
            try {
                if (busy) throw new IllegalStateException("busy");
                if (old != null && old.isBinderAlive()) {
                    ITaskService remote = ITaskService.Stub.asInterface(old);
                    for (String status : new String[]{remote.getRearVirtualCastStatus(), remote.getRearInputProxyStatus()}) {
                        String value = new JSONObject(status).optString("state", "idle");
                        if (!value.equals("idle") && !value.equals("stopped")) throw new IllegalStateException("busy");
                    }
                    int rear = RearDisplay.id();
                    String foreground = rear > 0 ? remote.getForegroundAppOnDisplay(rear) : null;
                    if (foreground != null && !foreground.startsWith(context.getPackageName() + ":")
                            && !foreground.startsWith("com.xiaomi.subscreencenter:")
                            && !foreground.startsWith("com.xiaomi.mirror:")
                            && !foreground.startsWith("com.miui.home:")
                            && !foreground.startsWith("com.android.systemui:")) throw new IllegalStateException("busy");
                }
            } catch (Exception failure) { error = "busy".equals(failure.getMessage()) ? "busy" : "failed"; }
            final String result = error;
            onMain(() -> {
                if (sequence != switchSequence) return;
                ++switchSequence;
                try {
                    if (result != null) { state = binder != null && binder.isBinderAlive() ? previous : PrivilegeBackend.State.DISCONNECTED; completion.accept(result); return; }
                    boolean notify = binder != null;
                    detach();
                    if (notify) for (ServiceConnection owner : new ArrayList<>(consumers.keySet())) {
                        if (consumers.containsKey(owner)) owner.onServiceDisconnected(component);
                    }
                    mode = next;
                    if (persistChoice) mode.save(context);
                    backend = createBackend(); failures = 0;
                    state = PrivilegeBackend.State.DISCONNECTED;
                    completion.accept(null);
                } finally { PrivilegeOperations.endSwitch(); }
                connect();
            });
        });
    }

    private void add(Context supplied, ServiceConnection consumer) {
        initialize(supplied);
        boolean added = !consumers.containsKey(consumer);
        consumers.put(consumer, consumer.getClass().getName());
        if (added) Log.i(TAG, "acquire owner=" + consumers.get(consumer) + " owners=" + consumers.size());
        if (state == PrivilegeBackend.State.SWITCHING) return;
        if (binder != null && binder.isBinderAlive()) {
            if (added) consumer.onServiceConnected(component, binder);
        } else {
            connect();
        }
    }

    private void remove(ServiceConnection consumer) {
        String owner = consumers.remove(consumer);
        if (owner == null) return;
        Log.i(TAG, "release owner=" + owner + " owners=" + consumers.size());
        if (consumers.isEmpty()) {
            handler.removeCallbacks(retry);
            detach();
        }
    }

    private void connect() { connect(false); }
    private void connect(boolean allowRequest) {
        handler.removeCallbacks(retry);
        if (consumers.isEmpty() || binding || state == PrivilegeBackend.State.SWITCHING) return;
        if (binder != null) {
            if (binder.isBinderAlive()) return;
            disconnect("binder_not_alive"); return;
        }
        if (mode == PrivilegeMode.ROOT && !allowRequest && (state == PrivilegeBackend.State.DENIED
                || state == PrivilegeBackend.State.ERROR || state == PrivilegeBackend.State.UNAVAILABLE)) return;
        long preparation = ++generation;
        connectionOperationId = UUID.randomUUID().toString();
        binding = true;
        state = mode == PrivilegeMode.ROOT && allowRequest ? PrivilegeBackend.State.AUTHORIZING : PrivilegeBackend.State.BINDING;
        recordConnection(FailureDiagnostics.Stage.CONNECTING, FailureDiagnostics.Outcome.UNCONFIRMED,
                FailureDiagnostics.Reason.UNKNOWN, null);
        if (mode == PrivilegeMode.ROOT && allowRequest) handler.postDelayed(() -> {
            if (preparation == generation && state == PrivilegeBackend.State.AUTHORIZING) {
                detach(); state = PrivilegeBackend.State.ERROR; lastConnectionEvent = "authorization_timeout";
                recordConnection(FailureDiagnostics.Stage.AUTHORIZING, FailureDiagnostics.Outcome.FAILED,
                        FailureDiagnostics.Reason.TIMEOUT, null);
                connectionOperationId = null;
            }
        }, 60000);
        backend.prepare(allowRequest, available -> onMain(() -> prepared(preparation, available)));
    }
    private void prepared(long preparation, PrivilegeBackend.State available) {
            if (preparation != generation || consumers.isEmpty()) return;
            if (state == PrivilegeBackend.State.SWITCHING) {
                handler.postDelayed(() -> prepared(preparation, available), 50); return;
            }
            if (available != PrivilegeBackend.State.READY) {
                binding = false; state = available;
                lastConnectionEvent = available.name().toLowerCase(java.util.Locale.ROOT);
                FailureDiagnostics.Reason reason = available == PrivilegeBackend.State.NEEDS_AUTHORIZATION
                        ? FailureDiagnostics.Reason.AUTHORIZATION_REQUIRED
                        : available == PrivilegeBackend.State.DENIED ? FailureDiagnostics.Reason.PERMISSION_DENIED
                        : available == PrivilegeBackend.State.UNAVAILABLE ? FailureDiagnostics.Reason.BACKEND_UNAVAILABLE
                        : FailureDiagnostics.Reason.UNKNOWN;
                FailureDiagnostics.Stage stage = available == PrivilegeBackend.State.NEEDS_AUTHORIZATION
                        || available == PrivilegeBackend.State.DENIED
                        ? FailureDiagnostics.Stage.AUTHORIZING : FailureDiagnostics.Stage.CONNECTING;
                FailureDiagnostics.Outcome outcome = available == PrivilegeBackend.State.NEEDS_AUTHORIZATION
                        || available == PrivilegeBackend.State.DENIED
                        ? FailureDiagnostics.Outcome.REJECTED : FailureDiagnostics.Outcome.FAILED;
                recordConnection(stage, outcome, reason, null);
                connectionOperationId = null;
                return;
            }
            bindRemote();
    }

    private void bindRemote() {
        try {
            state = PrivilegeBackend.State.BINDING;
            long attempt = ++generation;
            binding = true;
            recordConnection(FailureDiagnostics.Stage.CONNECTING, FailureDiagnostics.Outcome.UNCONFIRMED,
                    FailureDiagnostics.Reason.UNKNOWN, null);
            lastConnectionEvent = "binding generation=" + attempt;
            bindStartedAt = SystemClock.elapsedRealtime();
            remoteConnection = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    onMain(() -> connected(attempt, service));
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    onMain(() -> {
                        if (attempt == generation) disconnect("service_disconnected");
                    });
                }
            };
            Log.i(TAG, "bind_start generation=" + attempt + " owners=" + consumers.size());
            handler.postDelayed(bindTimeout, bindTimeoutMs());
            backend.bind(remoteConnection);
        } catch (Exception e) {
            Log.e(TAG, "bind_failed", e);
            recordConnection(FailureDiagnostics.Stage.CONNECTING, FailureDiagnostics.Outcome.FAILED,
                    FailureDiagnostics.Reason.BIND_FAILED, null);
            connectionOperationId = null;
            disconnect("bind_failed");
        }
    }

    private void connected(long attempt, IBinder service) {
        if (attempt != generation || consumers.isEmpty() || state == PrivilegeBackend.State.SWITCHING) return;
        // The API may deliver the same connection more than once.
        if (binder != null && !binding && binder.isBinderAlive()) return;
        if (!service.isBinderAlive()) {
            disconnect("connected_binder_dead");
            return;
        }
        IBinder.DeathRecipient recipient = () -> onMain(() -> {
            if (attempt == generation) disconnect("task_service_died");
        });
        try {
            service.linkToDeath(recipient, 0);
        } catch (RemoteException e) {
            disconnect("link_to_death_failed");
            return;
        }
        RearDisplay.attach(ITaskService.Stub.asInterface(service));
        binder = service;
        deathRecipient = recipient;
        binding = false;
        state = PrivilegeBackend.State.READY;
        failures = 0;
        handler.removeCallbacks(bindTimeout);
        lastConnectionEvent = "ready generation=" + attempt;
        recordConnection(FailureDiagnostics.Stage.SERVICE_READY, FailureDiagnostics.Outcome.COMPLETED,
                FailureDiagnostics.Reason.UNKNOWN, connectedBackend(ITaskService.Stub.asInterface(service)));
        connectionOperationId = null;
        syncLabOverridesToShell();
        Log.i(TAG, "bind_ready generation=" + attempt + " elapsed_ms="
                + (SystemClock.elapsedRealtime() - bindStartedAt) + " owners=" + consumers.size());
        for (ServiceConnection consumer : new ArrayList<>(consumers.keySet())) {
            if (attempt == generation && binder == service && consumers.containsKey(consumer)) {
                consumer.onServiceConnected(component, service);
            }
        }
    }

    private void disconnect(String reason) {
        boolean switching = state == PrivilegeBackend.State.SWITCHING;
        lastConnectionEvent = reason;
        boolean wasConnected = binder != null;
        if (wasConnected || connectionOperationId != null) {
            if (connectionOperationId == null) connectionOperationId = UUID.randomUUID().toString();
            FailureDiagnostics.Reason diagnosticReason = "bind_timeout".equals(reason)
                    ? FailureDiagnostics.Reason.TIMEOUT
                    : "service_disconnected".equals(reason) || "shizuku_died".equals(reason)
                        || "task_service_died".equals(reason) || "binder_not_alive".equals(reason)
                        || "connected_binder_dead".equals(reason)
                        ? FailureDiagnostics.Reason.SERVICE_DISCONNECTED
                        : FailureDiagnostics.Reason.BIND_FAILED;
            recordConnection(wasConnected ? FailureDiagnostics.Stage.SERVICE_DISCONNECTED : FailureDiagnostics.Stage.CONNECTING,
                    FailureDiagnostics.Outcome.FAILED,
                    diagnosticReason, wasConnected ? transportKind() : null);
            connectionOperationId = null;
        }
        Log.w(TAG, "disconnected reason=" + reason + " owners=" + consumers.size());
        detach();
        if (wasConnected) {
            for (ServiceConnection consumer : new ArrayList<>(consumers.keySet())) {
                if (consumers.containsKey(consumer)) consumer.onServiceDisconnected(component);
            }
        }
        state = switching ? PrivilegeBackend.State.SWITCHING : PrivilegeBackend.State.DISCONNECTED;
        if (!switching && !consumers.isEmpty()) {
            handler.removeCallbacks(retry);
            if (mode == PrivilegeMode.SHIZUKU || ++failures <= 2) handler.postDelayed(retry, mode == PrivilegeMode.ROOT ? 1000L * failures : 1000);
            else state = PrivilegeBackend.State.ERROR;
        }
    }

    private FailureDiagnostics.PrivilegeBackend backendKind() {
        return mode == PrivilegeMode.ROOT ? FailureDiagnostics.PrivilegeBackend.ROOT
                : FailureDiagnostics.PrivilegeBackend.SHIZUKU;
    }

    private FailureDiagnostics.PrivilegeBackend transportKind() {
        if (backend instanceof RootBackend) return FailureDiagnostics.PrivilegeBackend.ROOT;
        if (backend instanceof ShizukuBackend) return FailureDiagnostics.PrivilegeBackend.SHIZUKU;
        return null;
    }

    private void recordConnection(FailureDiagnostics.Stage stage, FailureDiagnostics.Outcome outcome,
            FailureDiagnostics.Reason reason, FailureDiagnostics.PrivilegeBackend actualBackend) {
        Context appContext = context;
        String operationId = connectionOperationId;
        if (appContext == null || operationId == null) return;
        FailureDiagnostics.recordPrivilegeConnection(appContext, operationId, stage, outcome, reason,
                backendKind(), actualBackend);
    }

    private void detach() {
        ++generation; // Ignore callbacks from an earlier binding or an already released consumer.
        handler.removeCallbacks(bindTimeout);
        if (binder != null && deathRecipient != null) {
            try {
                binder.unlinkToDeath(deathRecipient, 0);
            } catch (RuntimeException e) {
                Log.w(TAG, "unlink_failed", e);
            }
        }
        binder = null;
        deathRecipient = null;
        binding = false;
        if (state != PrivilegeBackend.State.SWITCHING) state = PrivilegeBackend.State.DISCONNECTED;
        if (remoteConnection != null) {
            try {
                // Safe here: this manager is the ONLY connection for this component.
                // remove=false clears all API connections for the component, but does not kill it.
                backend.unbind(remoteConnection);
            } catch (Exception e) {
                Log.w(TAG, "detach_failed", e);
            }
            remoteConnection = null;
        }
    }
}
