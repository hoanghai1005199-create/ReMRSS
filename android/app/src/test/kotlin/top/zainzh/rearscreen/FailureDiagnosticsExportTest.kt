package top.zainzh.rearscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureDiagnosticsExportTest {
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
