package top.zainzh.rearscreen

import android.content.Context
import androidx.annotation.StringRes
import org.json.JSONObject
import top.zainzh.rearscreen.FailureDiagnostics.Reason

/** A bounded failure result for wallpaper launches, shared by the host, service and diagnostic export. */
internal enum class WallpaperLaunchFailure(@StringRes @JvmField val message: Int, @JvmField val reason: Reason) {
    PERMISSION(R.string.ai_rear_launch_permission, Reason.AUTHORIZATION_REQUIRED),
    DISCONNECTED(R.string.ai_rear_launch_disconnected, Reason.SERVICE_DISCONNECTED),
    CONNECTING(R.string.ai_rear_launch_connecting, Reason.CAPABILITY_UNAVAILABLE),
    PREPARE(R.string.ai_rear_shortcuts_not_prepared, Reason.CAPABILITY_UNAVAILABLE),
    BUSY(R.string.ai_rear_shortcuts_rear_busy, Reason.RESOURCE_BUSY),
    OCCUPANCY_UNKNOWN(R.string.ai_rear_launch_occupancy, Reason.OCCUPANCY_UNKNOWN),
    TARGET(R.string.ai_rear_launch_target, Reason.VALIDATION_FAILED),
    TIMEOUT(R.string.ai_rear_launch_timeout, Reason.TIMEOUT),
    DISPLAY(R.string.ai_rear_launch_display, Reason.DISPLAY_CONDITION_UNMET),
    DISPLAY_CHANGED(R.string.ai_rear_launch_display_changed, Reason.DISPLAY_CONDITION_UNMET),
    LOCK(R.string.ai_rear_unlocked_blocked, Reason.POLICY_DISABLED),
    VIRTUAL(R.string.ai_rear_shortcuts_virtual, Reason.POLICY_DISABLED),
    PREPARING(R.string.ai_rear_shortcuts_preparing, Reason.CAPABILITY_UNAVAILABLE),
    LIST(R.string.ai_rear_launch_list, Reason.UNKNOWN),
    UNKNOWN(R.string.ai_rear_app_open_error, Reason.UNKNOWN);

    fun toResult(): JSONObject = JSONObject().put("wallpaperFailure", name)

    fun record(context: Context, operationId: String, outcome: FailureDiagnostics.Outcome) {
        FailureDiagnostics.record(context, FailureDiagnostics.Record(operationId, System.currentTimeMillis(),
            FailureDiagnostics.Feature.WALLPAPER, FailureDiagnostics.Entry.WALLPAPER_SHORTCUT,
            FailureDiagnostics.Stage.START, outcome, reason, emptySet()))
    }

    class Rejected @JvmOverloads constructor(val failure: WallpaperLaunchFailure, cause: Throwable? = null) :
        IllegalStateException(failure.name, cause)

    companion object {
        @JvmStatic fun fromResult(result: JSONObject): WallpaperLaunchFailure? =
            if (!result.has("wallpaperFailure")) null
            else entries.firstOrNull { it.name == result.optString("wallpaperFailure") } ?: UNKNOWN

        @JvmStatic fun fromMessage(@StringRes message: Int): WallpaperLaunchFailure =
            entries.firstOrNull { it.message == message } ?: UNKNOWN

        @JvmStatic fun forUnavailableService(state: PrivilegeBackend.State): WallpaperLaunchFailure = when (state) {
            PrivilegeBackend.State.NEEDS_AUTHORIZATION, PrivilegeBackend.State.DENIED -> PERMISSION
            PrivilegeBackend.State.AUTHORIZING, PrivilegeBackend.State.BINDING, PrivilegeBackend.State.SWITCHING -> CONNECTING
            else -> DISCONNECTED
        }

        // Match only exact, host-owned failure signals. Arbitrary platform errors (including
        // SecurityException) must not be presented as proof of missing user permissions.
        @JvmStatic fun fromException(error: Throwable): WallpaperLaunchFailure {
            var current: Throwable? = error
            repeat(8) {
                val cause = current ?: return UNKNOWN
                if (cause is Rejected) return cause.failure
                val failure = when (cause.message) {
                    "Control service disconnected", "parked_cast_service_disconnected" -> DISCONNECTED
                    "replacement_in_progress", "parked_wallpaper_cast_or_input_busy",
                    "parked_wallpaper_rear_other_task_visible" -> BUSY
                    "parked_wallpaper_rear_snapshot_unavailable" -> OCCUPANCY_UNKNOWN
                    "parked_wallpaper_not_a_new_task", "parked_wallpaper_launch_no_longer_eligible",
                    "parked_wallpaper_launch_refused", "Activity launch failed" -> TARGET
                    "Target activity did not enter the virtual display", "wallpaper_touch_wait_expired" -> TIMEOUT
                    "Rear host does not contain the safe viewport" -> DISPLAY
                    "Rear output area changed before start", "Rear render plan changed before start",
                    "parked_cast_display_changed", "parked_wallpaper_rear_display_mismatch",
                    "parked_wallpaper_rear_display_not_on", "Rear safe area changed; restart casting",
                    "Rear Surface resized; restart casting" -> DISPLAY_CHANGED
                    "parked_cast_host_not_foreground", "parked_cast_request_stale",
                    "parked_cast_authority_or_lock_changed", "parked_wallpaper_authorization_changed",
                    "parked_wallpaper_app_request_changed", "parked_wallpaper_backend_owner_changed",
                    "parked_wallpaper_rear_host_missing", "parked_wallpaper_rear_host_identity_mismatch",
                    "parked_wallpaper_rear_host_not_visible",
                    "Main task / rear host unavailable", "Rear host changed during previous session cleanup" -> PREPARE
                    else -> null
                }
                if (failure != null) return failure
                current = cause.cause.takeUnless { it === cause }
            }
            return UNKNOWN
        }
    }
}
