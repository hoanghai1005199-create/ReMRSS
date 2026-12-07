package top.zainzh.rearscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureDiagnosticsExportTest {
    @Test
    fun rejectedNotificationReplacementIsProjectedWithoutSourceContent() {
        val record = FailureDiagnostics.notificationReplacementRejectedRecord(
            operationId = "notification-replacement-rejected-01",
            reason = FailureDiagnostics.Reason.NOTIFICATION_NOT_COVERED,
            timestampMs = 1_800_000_000_000,
        )

        val exported = FailureDiagnostics.reportRecords(listOf(record)).toString()
        val decoded = org.json.JSONArray(exported).getJSONObject(0)

        assertEquals("notification", decoded.getString("feature"))
        assertEquals("notification_action", decoded.getString("entry"))
        assertEquals("rejected", decoded.getString("outcome"))
        assertEquals("notification_not_covered", decoded.getString("reason"))
        assertEquals("notification", decoded.getString("reasonCategory"))
        assertFalse(exported.contains("private notification"))
        assertFalse(exported.contains("packageName"))
        assertFalse(exported.contains("source"))
    }

    @Test
    fun wallpaperInspectionClassifiesOnlyExplicitPrewriteRejections() {
        assertEquals(FailureDiagnostics.Reason.BACKUP_INCOMPLETE,
            FailureDiagnostics.wallpaperPrewriteReason(IllegalStateException("WALLPAPER_LEGACY_BACKUP_INVALID")))
        assertEquals(FailureDiagnostics.Reason.VALIDATION_FAILED,
            FailureDiagnostics.wallpaperPrewriteReason(IllegalStateException("WALLPAPER_LEGACY_UNVERIFIED")))
        assertEquals(FailureDiagnostics.Reason.VALIDATION_FAILED,
            FailureDiagnostics.wallpaperPrewriteReason(IllegalStateException("WALLPAPER_ADOPTION_CHANGED")))
        assertEquals(FailureDiagnostics.Reason.PERMISSION_DENIED,
            FailureDiagnostics.wallpaperPrewriteReason(SecurityException("permission denied")))
        assertEquals(null, FailureDiagnostics.wallpaperPrewriteReason(IllegalStateException("unrecognized")))
        assertEquals(null, FailureDiagnostics.wallpaperPrewriteReason(java.io.IOException("CONTROL_SERVICE_DISCONNECTED")))
    }

    @Test
    fun wallpaperPrewriteOccupancyRejectionExportsOnlySafeTypedEvidence() {
        val report = FailureDiagnostics.reportRecords(listOf(
            FailureDiagnostics.wallpaperPrewriteRejectedRecord(
                operationId = "wallpaper-preflight-01",
                timestampMs = 1_800_000_000_000,
                reason = FailureDiagnostics.Reason.WALLPAPER_LEGACY_OWNER_ACTIVE,
            ),
        )).toString()
        val decoded = org.json.JSONArray(report).getJSONObject(0)

        assertEquals("wallpaper", decoded.getString("feature"))
        assertEquals("wallpaper_studio", decoded.getString("entry"))
        assertEquals("check", decoded.getString("stage"))
        assertEquals("rejected", decoded.getString("outcome"))
        assertEquals("wallpaper_legacy_owner_active", decoded.getString("reason"))
        assertEquals("source_not_written", decoded.getJSONArray("evidence").getString(0))
        assertFalse(decoded.has("slot"))
        assertFalse(decoded.has("title"))
        assertFalse(decoded.has("owner"))
        assertFalse(decoded.has("ticket"))
        assertFalse(report.contains("secret"))
    }

    @Test
    fun lockedNotificationAdmissionFailureIsClassifiedInTheExportedReport() {
        val operationId = "notification-replacement-01"
        val record = FailureDiagnostics.notificationAdmissionRejectedRecord(
            operationId = operationId,
            timestampMs = 1_800_000_000_000,
        )

        val exported = FailureDiagnostics.reportRecords(listOf(record)).toString()
        val decoded = org.json.JSONArray(exported).getJSONObject(0)

        assertEquals(operationId, decoded.getString("operationId"))
        assertEquals("notification", decoded.getString("feature"))
        assertEquals("notification_action", decoded.getString("entry"))
        assertEquals("render", decoded.getString("stage"))
        assertEquals("rejected", decoded.getString("outcome"))
        assertEquals("notification_display_failed", decoded.getString("reason"))
        assertFalse(decoded.has("notificationBody"))
        assertFalse(decoded.has("exceptionText"))
        assertFalse(exported.contains("logcat"))
        assertTrue(decoded.has("evidence"))
    }
}
