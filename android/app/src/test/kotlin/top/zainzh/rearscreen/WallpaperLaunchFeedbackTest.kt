package top.zainzh.rearscreen

import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WallpaperLaunchFeedbackTest {
    @Test fun backendFailureUsesSpecificFeedbackAndExportsTheSameReason() {
        val cases = listOf(
            Triple(WallpaperLaunchFailure.PERMISSION, R.string.ai_rear_launch_permission, "authorization_required"),
            Triple(WallpaperLaunchFailure.PREPARE, R.string.ai_rear_shortcuts_not_prepared, "capability_unavailable"),
            Triple(WallpaperLaunchFailure.BUSY, R.string.ai_rear_shortcuts_rear_busy, "resource_busy"),
            Triple(WallpaperLaunchFailure.OCCUPANCY_UNKNOWN, R.string.ai_rear_launch_occupancy, "occupancy_unknown"),
            Triple(WallpaperLaunchFailure.TIMEOUT, R.string.ai_rear_launch_timeout, "timeout"),
            Triple(WallpaperLaunchFailure.DISCONNECTED, R.string.ai_rear_launch_disconnected, "service_disconnected"),
            Triple(WallpaperLaunchFailure.CONNECTING, R.string.ai_rear_launch_connecting, "capability_unavailable"),
            Triple(WallpaperLaunchFailure.TARGET, R.string.ai_rear_launch_target, "validation_failed"),
            Triple(WallpaperLaunchFailure.DISPLAY, R.string.ai_rear_launch_display, "display_condition_unmet"),
            Triple(WallpaperLaunchFailure.DISPLAY_CHANGED, R.string.ai_rear_launch_display_changed, "display_condition_unmet"),
            Triple(WallpaperLaunchFailure.LIST, R.string.ai_rear_launch_list, "unknown"),
            Triple(WallpaperLaunchFailure.LOCK, R.string.ai_rear_unlocked_blocked, "policy_disabled"),
            Triple(WallpaperLaunchFailure.VIRTUAL, R.string.ai_rear_shortcuts_virtual, "policy_disabled"),
            Triple(WallpaperLaunchFailure.PREPARING, R.string.ai_rear_shortcuts_preparing, "capability_unavailable"),
            Triple(WallpaperLaunchFailure.UNKNOWN, R.string.ai_rear_app_open_error, "unknown"),
        )
        val directory = Files.createTempDirectory("wallpaper-launch-feedback").toFile()
        try {
            val context = object : ContextWrapper(null) {
                override fun getNoBackupFilesDir(): File = directory
            }
            for ((failure, message, reason) in cases) {
                val received = WallpaperLaunchFailure.fromResult(failure.toResult())
                assertEquals(message, received?.message)
                assertEquals(failure, WallpaperLaunchFailure.fromMessage(message))
                val operationId = java.util.UUID.randomUUID().toString()
                received!!.record(context, operationId, FailureDiagnostics.Outcome.FAILED)
                val records = FailureDiagnostics.report(context).getJSONArray("records")
                val record = (0 until records.length()).map { records.getJSONObject(it) }
                    .single { it.getString("operationId") == operationId }
                assertEquals("wallpaper", record.getString("feature"))
                assertEquals("wallpaper_shortcut", record.getString("entry"))
                assertEquals("start", record.getString("stage"))
                assertEquals("failed", record.getString("outcome"))
                assertEquals(reason, record.getString("reason"))
            }
            assertEquals(WallpaperLaunchFailure.entries.toSet(), cases.map { it.first }.toSet())
            assertEquals(cases.size, cases.map { it.second }.toSet().size)
        } finally { directory.deleteRecursively() }
    }

    @Test fun connectedPermissionButMissingServiceIsNotReportedAsPermissionDenial() {
        for (state in PrivilegeBackend.State.values()) {
            val expected = when (state) {
                PrivilegeBackend.State.NEEDS_AUTHORIZATION, PrivilegeBackend.State.DENIED -> WallpaperLaunchFailure.PERMISSION
                PrivilegeBackend.State.AUTHORIZING, PrivilegeBackend.State.BINDING, PrivilegeBackend.State.SWITCHING -> WallpaperLaunchFailure.CONNECTING
                else -> WallpaperLaunchFailure.DISCONNECTED
            }
            assertEquals(state.name, expected, WallpaperLaunchFailure.forUnavailableService(state))
        }
    }

    @Test fun successAndUnknownBackendResultAreNotConfusedWithPermissionDenial() {
        assertEquals(null, WallpaperLaunchFailure.fromResult(org.json.JSONObject().put("id", "session")))
        assertEquals(WallpaperLaunchFailure.UNKNOWN,
            WallpaperLaunchFailure.fromResult(org.json.JSONObject().put("wallpaperFailure", "unrecognized")))
        assertNotEquals(WallpaperLaunchFailure.PERMISSION, WallpaperLaunchFailure.fromException(SecurityException("unknown policy")))
        assertEquals(WallpaperLaunchFailure.BUSY,
            WallpaperLaunchFailure.fromException(IllegalStateException("parked_wallpaper_cast_or_input_busy")))
        assertEquals(WallpaperLaunchFailure.OCCUPANCY_UNKNOWN,
            WallpaperLaunchFailure.fromException(IllegalStateException("parked_wallpaper_rear_snapshot_unavailable")))
        assertEquals(WallpaperLaunchFailure.TIMEOUT,
            WallpaperLaunchFailure.fromException(java.io.IOException("Target activity did not enter the virtual display")))
        assertEquals(WallpaperLaunchFailure.DISPLAY_CHANGED,
            WallpaperLaunchFailure.fromException(IllegalStateException("Rear output area changed before start")))
        assertEquals(WallpaperLaunchFailure.DISCONNECTED,
            WallpaperLaunchFailure.fromException(IllegalStateException("Control service disconnected")))
        assertEquals(WallpaperLaunchFailure.TARGET,
            WallpaperLaunchFailure.fromException(java.io.IOException("parked_wallpaper_not_a_new_task")))
        assertEquals(WallpaperLaunchFailure.DISPLAY,
            WallpaperLaunchFailure.fromException(WallpaperLaunchFailure.Rejected(WallpaperLaunchFailure.DISPLAY)))
    }
}
