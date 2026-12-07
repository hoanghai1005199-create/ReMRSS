package top.zainzh.rearscreen;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;
import org.json.JSONObject;
import top.zainzh.rearscreen.platform.LegacyDisplayOccupancy;

/** Shared magnet switch/return flow for the selected virtual/direct mode. */
final class VirtualCastUriFlow {
    private static final String TAG = "VirtualCastUriFlow";
    static final String HOST = "top.zainzh.rearscreen.VirtualRearHostActivity";
    static final String EXTRA_SESSION = "virtualCastSessionId";
    private static final int HOST_START_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK;
    private static final int WINDOWING_MODE_FULLSCREEN = 1;

    static boolean isPhysicalCastActive() { return RearScreenKeeperService.isPhysicalCastRunning(); }

    /** Existing internal callers keep their original behavior without acquiring a report operation. */
    static boolean handle(Context context, ITaskService remote, Uri uri) {
        return handle(context, remote, uri, null, null);
    }

    static boolean handle(Context context, ITaskService remote, Uri uri, String operationId,
            FailureDiagnostics.Entry entry) {
        if (!("switch".equals(uri.getHost()) || "return".equals(uri.getHost()))) return false;
        try {
            JSONObject before = new JSONObject(remote.getRearVirtualCastStatus());
            if ("return".equals(uri.getHost())) {
                Log.i(TAG, "cast_dispatch mode=virtual action=return state=" + before.optString("state", "unknown"));
                return stop(context, remote, uri, before, operationId, entry);
            }
            if ("starting".equals(before.optString("state"))) {
                Log.i(TAG, "cast_gate mode=virtual stage=session state=" + before.optString("state") + " result=busy");
                toast(context, "虚拟背屏已在投放，请先停止当前投放");
                record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
                        FailureDiagnostics.Outcome.REJECTED, FailureDiagnostics.Reason.RESOURCE_BUSY,
                        FailureDiagnostics.CastMode.VIRTUAL);
                return true;
            }
            if ("running".equals(before.optString("state"))) {
                Log.i(TAG, "cast_gate mode=virtual stage=session result=busy");
                toast(context, "虚拟背屏已在投放，请先停止当前投放");
                record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
                        FailureDiagnostics.Outcome.REJECTED, FailureDiagnostics.Reason.RESOURCE_BUSY,
                        FailureDiagnostics.CastMode.VIRTUAL);
                return true;
            }
            if (isPhysicalCastActive()) {
                toast(context, "请先停止当前投放，再开始新的投放");
                record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
                        FailureDiagnostics.Outcome.REJECTED, FailureDiagnostics.Reason.RESOURCE_BUSY,
                        FailureDiagnostics.CastMode.VIRTUAL);
                return true;
            }
            if (!RearCastMode.useVirtual(context)) {
                // The retired physical input comparison must not leak into normal direct casting.
                RearInputProxySession.setEnabled(context, false);
                Log.i(TAG, "cast_dispatch mode=physical action=switch source=virtual_uri_router");
                record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
                        FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.UNKNOWN,
                        FailureDiagnostics.CastMode.DIRECT);
                return false;
            }
            Log.i(TAG, "cast_dispatch mode=virtual action=switch");
            VirtualCastRequest.rotation(uri.getQueryParameter("rotation"));
            int density = VirtualCastRequest.density(uri.getQueryParameter("dpi"));
            finishOldHost(remote, before);
            RearDisplayCastOccupancy.Result occupancy;
            try {
                occupancy = RearDisplayCastOccupancy.query(remote, context.getPackageName(), RearDisplay.requireId());
            } catch (Exception unavailable) {
                recordOccupancyUnavailable(context, operationId, entry, FailureDiagnostics.CastMode.VIRTUAL);
                throw unavailable;
            }
            Log.i(TAG, "cast_gate mode=virtual stage=entry disposition=" + occupancy.disposition
                    + " hidden_tasks=" + occupancy.hiddenTasks + " result=" + (occupancy.allowed() ? "allow" : "busy"));
            if (!occupancy.allowed()) {
                recordOccupancyGate(context, operationId, entry, FailureDiagnostics.CastMode.VIRTUAL, occupancy);
                throw new IllegalStateException("背屏已有其他应用，请先停止投放");
            }
            if (isPhysicalCastActive()) {
                record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
                        FailureDiagnostics.Outcome.REJECTED, FailureDiagnostics.Reason.RESOURCE_BUSY,
                        FailureDiagnostics.CastMode.VIRTUAL);
                throw new IllegalStateException("请先停止上一轮投放");
            }
            String targetPackage, launchComponent = null;
            int task;
            if (VirtualCastRequest.yes(uri.getQueryParameter("current"))) {
                Log.i(TAG, "cast_target mode=virtual kind=main_foreground");
                String[] parts = awaitForeground(context, remote).split(":");
                targetPackage = VirtualCastRequest.packageName(parts[0]);
                task = Integer.parseInt(parts[1]);
                if (!remote.isTaskOnDisplay(task, 0)) throw new IllegalStateException("目标任务已离开主屏");
            } else {
                String activity = uri.getQueryParameter("activity"), pkg = uri.getQueryParameter("packageName");
                Log.i(TAG, "cast_target mode=virtual kind=" + (activity != null ? "explicit_activity" : "package_launch"));
                if (activity != null) {
                    launchComponent = VirtualCastRequest.component(activity);
                    pkg = activity.substring(0, activity.indexOf('/'));
                } else {
                    pkg = VirtualCastRequest.packageName(pkg);
                    android.content.Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
                    if (launch == null || launch.getComponent() == null) throw new IllegalStateException("未找到应用启动入口");
                    launchComponent = VirtualCastRequest.component(launch.getComponent().flattenToString());
                }
                if (pkg.equals(context.getPackageName())) throw new IllegalArgumentException("请选择要投放的其他应用");
                targetPackage = pkg;
                task = remote.getTaskIdByPackage(pkg);
                if (task >= 0 && !remote.isTaskOnDisplay(task, 0)) throw new IllegalStateException("目标应用已在其他显示屏");
                // Existing package casts preserve their page; explicit Activity requests launch on the owned virtual display.
                if (task >= 0 && activity == null) launchComponent = null;
            }
            remote.executeShellCommand("input -d " + RearDisplay.requireId() + " keyevent KEYCODE_WAKEUP");
            if (!remote.executeShellCommand("am start -f " + HOST_START_FLAGS + " --display " + RearDisplay.requireId() + " --windowingMode " + WINDOWING_MODE_FULLSCREEN + " -n " + context.getPackageName() + "/" + HOST
                    + " --ei task " + task + " --ei dpi " + density
                    + " --ez explicitDpi " + (uri.getQueryParameter("dpi") != null) + " --es targetPackage " + targetPackage
                    + (launchComponent == null ? "" : " --es component '" + launchComponent + "'") + " --ez managed true"))
                throw new IllegalStateException("背屏显示宿主未启动");
            long end = SystemClock.uptimeMillis() + 8000;
            do {
                JSONObject state = new JSONObject(remote.getRearVirtualCastStatus());
                if (targetPackage.equals(state.optString("package")) && !state.optString("id").equals(before.optString("id"))) {
                    if ("running".equals(state.optString("state"))) {
                        RearAnimationManager.projectionStarted(context);
                        record(context, operationId, entry, FailureDiagnostics.Stage.RENDER,
                                FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN,
                                FailureDiagnostics.CastMode.VIRTUAL);
                        Log.i(TAG, "cast_stage mode=virtual target=owned_display status=running result=committed");
                        toast(context, "已投放到虚拟背屏");
                        return true;
                    }
                    if ("stopped".equals(state.optString("state"))) {
                        record(context, operationId, entry, FailureDiagnostics.Stage.START,
                                FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE,
                                FailureDiagnostics.CastMode.VIRTUAL);
                        Log.i(TAG, "cast_stage mode=virtual target=owned_display status=stopped result=not_committed");
                        throw new IllegalStateException(state.optString("reason"));
                    }
                }
                Thread.sleep(100);
            } while (SystemClock.uptimeMillis() < end);
            // Finish only the host we just requested; its queued start then scoped stop releases resources.
            remote.executeShellCommand("am start --display " + RearDisplay.requireId() + " -n " + context.getPackageName() + "/" + HOST + " --ez stop true");
            Log.i(TAG, "cast_stage mode=virtual target=owned_display status=timeout result=cancel_requested");
            record(context, operationId, entry, FailureDiagnostics.Stage.START,
                    FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.TIMEOUT,
                    FailureDiagnostics.CastMode.VIRTUAL);
            throw new IllegalStateException("虚拟背屏启动超时，已取消");
        } catch (Exception e) {
            Log.e(TAG, "cast_result mode=" + (RearCastMode.useVirtual(context) ? "virtual" : "physical")
                    + " result=failed error=" + e.getClass().getSimpleName());
            toast(context, "虚拟背屏：" + e.getMessage());
            return true; // Never silently fall through into the physical rear path on failure.
        }
    }

    private static String awaitForeground(Context context, ITaskService remote) throws Exception {
        CurrentMainTaskSelector.Result result = CurrentMainTaskSelector.await(
                displayId -> remote.getDisplayCastOccupancy(displayId), context.getPackageName(), 4000, 100);
        if (result.target != null) return result.target.legacyForegroundValue();
        Log.i(TAG, "cast_target mode=virtual kind=main_foreground result=unresolved reason=" + result.reason);
        throw new IllegalStateException("无法确认当前主屏应用，请回到目标应用后重试");
    }
    private static boolean stop(Context context, ITaskService remote, Uri uri, JSONObject state,
            String operationId, FailureDiagnostics.Entry entry) throws Exception {
        if (!("running".equals(state.optString("state")) || "starting".equals(state.optString("state")))) {
            String physicalTask = RearScreenKeeperService.physicalCastTask();
            boolean keeperOwnsTask = physicalTask != null;
            long ownerGeneration = keeperOwnsTask ? RearScreenKeeperService.physicalCastOwnerGeneration() : 0L;
            if (physicalTask == null)
                physicalTask = LegacyDisplayOccupancy.physicalProjectionTask(context, remote, RearDisplay.requireId());
            if (LegacyDisplayOccupancy.hasControlledPhysicalProjectionRecord(context)) {
                // This receiver is exported; query parameters cannot authorize teardown of a
                // controlled physical owner. Recovery is available only through its private,
                // generation-bound Keeper notification action.
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.REJECTED, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE,
                        FailureDiagnostics.CastMode.DIRECT);
                throw new IllegalStateException(context.getString(R.string.ui_direct_cast_return_notification));
            }
            if (physicalTask != null) {
                String[] parts = physicalTask.split(":", 2);
                int taskId = parts.length == 2 ? Integer.parseInt(parts[1]) : -1;
                if (ownerGeneration <= 0L && taskId > 0)
                    ownerGeneration = LegacyDisplayOccupancy.physicalProjectionGeneration(context, taskId, RearDisplay.requireId());
                boolean launcherDisabled = taskId > 0 && (keeperOwnsTask ||
                        LegacyDisplayOccupancy.physicalProjectionLauncherDisabled(
                                context, taskId, RearDisplay.requireId()));
                return stopDirect(context, remote, uri, physicalTask, keeperOwnsTask, launcherDisabled,
                        ownerGeneration, operationId, entry);
            }
            if (LegacyDisplayOccupancy.hasPhysicalProjection(context, remote, RearDisplay.requireId())) {
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN,
                        FailureDiagnostics.CastMode.DIRECT);
                throw new IllegalStateException("无法确认直接投放归属，请稍后重试");
            }
            String rear = remote.getForegroundAppOnDisplay(RearDisplay.requireId());
            if (rear != null && !rear.startsWith("com.xiaomi.subscreencenter:") && !rear.startsWith(context.getPackageName() + ":")) {
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.SKIPPED, FailureDiagnostics.Reason.UNKNOWN,
                        FailureDiagnostics.CastMode.DIRECT);
                return false;
            }
            Log.i(TAG, "return_noop");
            record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                    FailureDiagnostics.Outcome.SKIPPED, FailureDiagnostics.Reason.UNKNOWN,
                    FailureDiagnostics.CastMode.DIRECT);
            return true;
        }
        String foreground = remote.getForegroundAppOnDisplay(state.getInt("display"));
        String pkg = state.optString("package"), frontPackage = "";
        int frontTask = -1;
        if (foreground != null && foreground.matches("[^:]+:[0-9]+")) {
            String[] parts = foreground.split(":"); frontPackage = parts[0]; frontTask = Integer.parseInt(parts[1]);
        }
        if (!VirtualCastRequest.matchesReturn(uri.getQueryParameter("current"), uri.getQueryParameter("taskId"),
                uri.getQueryParameter("packageName"), state.getInt("task"), frontTask, pkg, frontPackage)) {
            Log.i(TAG, "return_ignored selector_mismatch id=" + state.getString("id"));
            toast(context, "指定应用不在当前虚拟背屏投放中");
            record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                    FailureDiagnostics.Outcome.SKIPPED, FailureDiagnostics.Reason.VALIDATION_FAILED,
                    FailureDiagnostics.CastMode.VIRTUAL);
            return true;
        }
        String id = state.getString("id");
        remote.stopRearVirtualCast(id);
        boolean stopConfirmed = false;
        try {
            JSONObject terminal = new JSONObject(remote.getRearVirtualCastStatus());
            stopConfirmed = id.equals(terminal.optString("id")) && "stopped".equals(terminal.optString("state"))
                    && !terminal.optBoolean("outputAvailable", true);
        } catch (Exception unavailable) {
            Log.i(TAG, "virtual_return_readback_unavailable");
        }
        finishOldHost(remote, state);
        // Keeper teardown also uses this ID, so a late callback cannot stop a newer cast.
        RearScreenKeeperService.stopVirtualSession(id);
        record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                stopConfirmed ? FailureDiagnostics.Outcome.COMPLETED : FailureDiagnostics.Outcome.UNCONFIRMED,
                FailureDiagnostics.Reason.UNKNOWN, FailureDiagnostics.CastMode.VIRTUAL);
        Log.i(TAG, "return_stopped id=" + id);
        toast(context, "投放已停止，应用已返回主屏");
        return true;
    }

    private static void record(Context context, String operationId, FailureDiagnostics.Entry entry,
            FailureDiagnostics.Stage stage, FailureDiagnostics.Outcome outcome,
            FailureDiagnostics.Reason reason, FailureDiagnostics.CastMode actualMode) {
        if (operationId != null && entry != null)
            CastFailureDiagnostics.record(context, operationId, entry, stage, outcome, reason,
                    null, actualMode);
    }

    private static void recordOccupancyGate(Context context, String operationId, FailureDiagnostics.Entry entry,
            FailureDiagnostics.CastMode actualMode, RearDisplayCastOccupancy.Result occupancy) {
        if (operationId != null && entry != null)
            CastFailureDiagnostics.recordOccupancyGate(context, operationId, entry, null, actualMode, occupancy);
    }

    private static void recordOccupancyUnavailable(Context context, String operationId,
            FailureDiagnostics.Entry entry, FailureDiagnostics.CastMode actualMode) {
        if (operationId != null && entry != null)
            CastFailureDiagnostics.recordOccupancyUnavailable(context, operationId, entry, null, actualMode);
    }
    private static boolean stopDirect(Context context, ITaskService remote, Uri uri, String physicalTask,
                                      boolean keeperOwnsTask, boolean launcherDisabled, long ownerGeneration,
                                      String operationId, FailureDiagnostics.Entry entry) throws Exception {
        String[] parts = physicalTask.split(":");
        if (parts.length != 2) throw new IllegalStateException("直接投放任务信息无效");
        String pkg = parts[0]; int task = Integer.parseInt(parts[1]);
        if (!VirtualCastRequest.matchesReturn(uri.getQueryParameter("current"), uri.getQueryParameter("taskId"),
                uri.getQueryParameter("packageName"), task, task, pkg, pkg)) {
            Log.i(TAG, "return_direct_ignored selector_mismatch task=" + task);
            return true;
        }
        PhysicalCastReturnFlow.Result result = PhysicalCastReturnFlow.stop(physicalTask, keeperOwnsTask,
                launcherDisabled, ownerGeneration, new PhysicalCastReturnFlow.Port() {
                    @Override public boolean isExactTaskOnRear(int taskId, String packageName) throws Exception {
                        return remote.isTaskOnDisplay(taskId, RearDisplay.requireId())
                                && packageName.equals(remote.getPackageNameFromTaskId(taskId));
                    }
                    @Override public boolean moveExactTaskToMain(int taskId) throws Exception {
                        return remote.moveTaskToDisplay(taskId, 0);
                    }
                    @Override public boolean mayRestoreLauncher() {
                        try {
                            JSONObject latest = new JSONObject(remote.getRearVirtualCastStatus());
                            String latestState = latest.optString("state", "unknown");
                            if (!("idle".equals(latestState) || "stopped".equals(latestState))) return false;
                            RearDisplayCastOccupancy.Result occupancy = RearDisplayCastOccupancy.query(
                                    remote, context.getPackageName(), RearDisplay.requireId());
                            return occupancy.disposition != RearDisplayCastOccupancy.OwnerDisposition.UNKNOWN
                                    && occupancy.disposition != RearDisplayCastOccupancy.OwnerDisposition.CORE_SCENE;
                        } catch (Exception unavailable) { return false; }
                    }
                    @Override public boolean restoreLauncher() throws Exception {
                        return remote.restoreSubScreenLauncherOnly();
                    }
                    @Override public boolean stopKeeperForExactTask(String exactTask, long generation) {
                        return RearScreenKeeperService.stopPhysicalSession(exactTask, generation);
                    }
                    @Override public void clearExactOwnership(int taskId, long generation) {
                        LegacyDisplayOccupancy.clearPhysicalProjection(context, taskId, RearDisplay.requireId(), generation);
                    }
                });
        switch (result) {
            case STOPPED:
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN,
                        FailureDiagnostics.CastMode.DIRECT);
                break;
            case MOVE_FAILED:
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE,
                        FailureDiagnostics.CastMode.DIRECT);
                break;
            case RESTORE_FAILED:
                record(context, operationId, entry, FailureDiagnostics.Stage.RESTORE,
                        FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE,
                        FailureDiagnostics.CastMode.DIRECT);
                break;
            case STOP_FAILED:
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.PARTIAL, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE,
                        FailureDiagnostics.CastMode.DIRECT);
                break;
            case INDETERMINATE:
                record(context, operationId, entry, FailureDiagnostics.Stage.RESTORE,
                        FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN,
                        FailureDiagnostics.CastMode.DIRECT);
                break;
            default:
                record(context, operationId, entry, FailureDiagnostics.Stage.STOP,
                        FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.UNKNOWN,
                        FailureDiagnostics.CastMode.DIRECT);
                break;
        }
        if (result == PhysicalCastReturnFlow.Result.MOVE_FAILED)
            throw new IllegalStateException("直接投放任务未能返回主屏");
        if (result == PhysicalCastReturnFlow.Result.RESTORE_FAILED)
            throw new IllegalStateException("任务已返回主屏；背屏启动器恢复失败，请稍后重试");
        if (result == PhysicalCastReturnFlow.Result.STOP_FAILED)
            throw new IllegalStateException("任务已返回主屏，但投放服务仍在清理；请稍后重试");
        Log.i(TAG, "return_direct_stopped task=" + task + " result=" + result);
        toast(context, "投放已停止，应用已返回主屏");
        return true;
    }
    private static void finishOldHost(ITaskService remote, JSONObject state) throws Exception {
        int host = state.optInt("host", -1);
        int rearDisplay = RearDisplay.requireId();
        if (host <= 0) return;
        if (!VirtualCastRequest.mayRemoveStaleVirtualHostTask(host, rearDisplay)) {
            Log.i(TAG, "cast_gate mode=virtual stage=old_host_cleanup result=preserve_active_scene");
            return;
        }
        if (host >= 0 && remote.isTaskOnDisplay(host, rearDisplay)) {
            remote.executeShellCommand("am stack remove " + host);
            long end = SystemClock.uptimeMillis() + 2000;
            while (remote.isTaskOnDisplay(host, RearDisplay.requireId()) && SystemClock.uptimeMillis() < end) Thread.sleep(50);
            if (remote.isTaskOnDisplay(host, RearDisplay.requireId())) throw new IllegalStateException("上一轮背屏宿主正在退出，请重试");
        }
    }
    private static void toast(Context context, String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context, text, Toast.LENGTH_SHORT).show());
    }
}
