package top.zainzh.rearscreen;

import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** One-shot Binder-edge receipts for the two real diagnostics entry-point regressions. */
final class DebugDiagnosticsBinderFixture {
    private static boolean wallpaperOwnerReceiptArmed;
    private static boolean wallpaperEditorReceiptActive;
    private static ITaskService wallpaperEditorService;
    private static final String WALLPAPER_ID = "r02privatefixture";
    private static final String WALLPAPER_TITLE = "R02_PRIVATE_FIXTURE_TITLE";
    private static final String WALLPAPER_TICKET = "android\nR02_PRIVATE_OWNER_TICKET";
    private static int keeperTaskId;
    private static int keeperRearDisplayId;
    private static boolean keeperReceiptArmed;
    private static boolean keeperReceiptActive;
    private static boolean keeperMoveObserved;
    private static boolean keeperLauncherRestoreObserved;
    private static boolean keeperLauncherRestoreConfirmed;

    private DebugDiagnosticsBinderFixture() { }

    static synchronized boolean armWallpaperOwnerReceipt() {
        if (!BuildConfig.DEBUG || wallpaperOwnerReceiptArmed || wallpaperEditorReceiptActive) return false;
        wallpaperOwnerReceiptArmed = true;
        return true;
    }

    static synchronized boolean wallpaperEditorReceiptActive() {
        return BuildConfig.DEBUG && (wallpaperOwnerReceiptArmed || wallpaperEditorReceiptActive);
    }

    static synchronized ITaskService wallpaperEditorService(ITaskService remote) {
        if (!BuildConfig.DEBUG || !wallpaperOwnerReceiptArmed) return remote;
        wallpaperOwnerReceiptArmed = false;
        wallpaperEditorReceiptActive = true;
        IBinder binder = remote == null ? new Binder() : null;
        wallpaperEditorService = decorate(remote, binder, (method, args) -> {
            if ("inspectAiRearWallpaperReplacement".equals(method.getName())
                    && args != null && args.length == 2 && args[1] == null)
                return WALLPAPER_TICKET;
            if ("listAiRearWallpapers".equals(method.getName()))
                return "[{\"id\":\"" + WALLPAPER_ID + "\",\"title\":\"" + WALLPAPER_TITLE
                        + "\",\"modified\":1,\"available\":true}]";
            if ("copyAiRearWallpaper".equals(method.getName())) return "none";
            return invoke(remote, method, args);
        });
        return wallpaperEditorService;
    }

    static synchronized boolean isWallpaperEditorService(ITaskService candidate) {
        return wallpaperEditorReceiptActive && candidate == wallpaperEditorService;
    }

    static synchronized String wallpaperFixtureId() { return WALLPAPER_ID; }
    static synchronized String wallpaperFixtureTitle() { return WALLPAPER_TITLE; }
    static synchronized String wallpaperFixtureTicket() { return WALLPAPER_TICKET; }

    static synchronized void finishWallpaperEditorReceipt() {
        wallpaperOwnerReceiptArmed = false;
        wallpaperEditorReceiptActive = false;
        wallpaperEditorService = null;
    }

    static synchronized boolean armKeeperReturn(int exactTaskId, boolean launcherRestoreConfirmed) {
        if (!BuildConfig.DEBUG || keeperReceiptArmed || keeperReceiptActive || exactTaskId <= 0) return false;
        keeperTaskId = exactTaskId;
        keeperRearDisplayId = 1;
        keeperMoveObserved = false;
        keeperLauncherRestoreObserved = false;
        keeperLauncherRestoreConfirmed = launcherRestoreConfirmed;
        keeperReceiptArmed = true;
        return true;
    }

    static synchronized boolean startKeeperFixture(Intent intent) {
        if (!BuildConfig.DEBUG || !keeperReceiptArmed || intent == null
                || !intent.getBooleanExtra("diagnosticsKeeperFixture", false)) return false;
        String task = intent.getStringExtra("lastMovedTask");
        if (task == null || !task.endsWith(":" + keeperTaskId)) return false;
        keeperReceiptArmed = false;
        keeperReceiptActive = true;
        return true;
    }

    static synchronized ITaskService keeperService(ITaskService remote) {
        if (!BuildConfig.DEBUG || !keeperReceiptActive) return null;
        IBinder binder = remote == null ? new Binder() : null;
        return decorate(remote, binder, (method, args) -> {
                    if ("moveTaskToDisplay".equals(method.getName()) && args != null && args.length == 2
                            && ((Integer) args[0]) == keeperTaskId && ((Integer) args[1]) == 0) {
                        synchronized (DebugDiagnosticsBinderFixture.class) { keeperMoveObserved = true; }
                        return true;
                    }
                    if ("isTaskOnDisplay".equals(method.getName()) && args != null && args.length == 2
                            && ((Integer) args[0]) == keeperTaskId && ((Integer) args[1]) == 0) {
                        synchronized (DebugDiagnosticsBinderFixture.class) { return keeperMoveObserved; }
                    }
                    if ("restoreSubScreenLauncherOnly".equals(method.getName())) {
                        synchronized (DebugDiagnosticsBinderFixture.class) {
                            keeperLauncherRestoreObserved = keeperMoveObserved;
                        }
                        return Boolean.valueOf(keeperLauncherRestoreConfirmed);
                    }
                    return invoke(remote, method, args);
                });
    }

    static synchronized boolean keeperFixtureActive() { return BuildConfig.DEBUG && keeperReceiptActive; }
    static synchronized int keeperRearDisplayId() { return keeperRearDisplayId; }
    static synchronized boolean keeperShouldAttemptLauncherRestore() { return keeperLauncherRestoreConfirmed; }

    static synchronized boolean keeperMoveObserved() { return keeperMoveObserved; }
    static synchronized boolean keeperLauncherRestoreObserved() { return keeperLauncherRestoreObserved; }

    static synchronized void finishKeeperReceipt() {
        keeperReceiptArmed = false;
        keeperReceiptActive = false;
    }

    private interface Receipt { Object invoke(Method method, Object[] args) throws Throwable; }

    private static ITaskService decorate(ITaskService remote, IBinder binder, Receipt receipt) {
        return (ITaskService) Proxy.newProxyInstance(ITaskService.class.getClassLoader(),
                new Class<?>[]{ITaskService.class}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        switch (method.getName()) {
                            case "equals": return proxy == (args == null ? null : args[0]);
                            case "hashCode": return System.identityHashCode(proxy);
                            case "toString": return "DebugDiagnosticsBinderFixture@"
                                    + Integer.toHexString(System.identityHashCode(proxy));
                            default: throw new UnsupportedOperationException(method.getName());
                        }
                    }
                    if ("asBinder".equals(method.getName())) return remote == null ? binder : remote.asBinder();
                    return receipt.invoke(method, args);
                });
    }

    private static Object invoke(ITaskService remote, Method method, Object[] args) throws Throwable {
        if (remote == null) return defaultValue(method.getReturnType());
        try {
            return method.invoke(remote, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        return null;
    }
}
