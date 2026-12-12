package top.zainzh.rearscreen

import android.content.ContextWrapper
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CompatibilityDiagnosticsReportTest {
    @Test
    fun serializedExportPreservesBusinessEvidenceAndProjectsProcessExits() {
        withFailureReport { failures, now ->
            val snapshot = JSONObject().put("snapshotTakenAtMs", now).put("package", "app.package")
            val serialized = CompatibilityDiagnosticsReport.serialize(snapshot, failures,
                { """{"events":["1700000000000 screenshot_failed private trace"],"secret":"private text"}""" },
                "app.package", { listOf(ProcessExitDiagnostics.Entry("app.package:private", now - 1, 4)) })
            val exported = JSONObject(serialized)
            assertBusinessFailure(exported)
            val exit = exported.getJSONObject("processExits").getJSONArray("records").getJSONObject(0)
            assertEquals("app_subprocess", exit.getString("process"))
            assertEquals(now - 1, exit.getLong("timestampMs"))
            assertEquals(4, exit.getInt("reason"))
            assertFalse(serialized.contains("private"))
            assertFalse(serialized.contains("trace"))
        }
    }

    @Test
    fun serializedExportSurvivesDisconnectedServiceAndExitReadFailure() {
        withFailureReport { failures, now ->
            val snapshot = JSONObject().put("snapshotTakenAtMs", now).put("package", "app.package")
            val serialized = CompatibilityDiagnosticsReport.serialize(snapshot, failures, null, "app.package") {
                throw SecurityException("private exception trace")
            }
            val exported = JSONObject(serialized)
            assertBusinessFailure(exported)
            assertEquals("unavailable", exported.getString("serviceError"))
            assertTrue(exported.getJSONObject("failureRecords").getJSONArray("knownGaps").toString()
                .contains("control_service_snapshot_unavailable"))
            assertEquals("unavailable", exported.getJSONObject("processExits").getString("status"))
            assertFalse(serialized.contains("private exception"))
            assertFalse(serialized.contains("trace"))
        }
    }

    private fun withFailureReport(block: (JSONObject, Long) -> Unit) {
        val directory = Files.createTempDirectory("process-exit-report").toFile()
        try {
            val context = object : ContextWrapper(null) {
                override fun getNoBackupFilesDir(): File = directory
            }
            val now = System.currentTimeMillis()
            val record = FailureDiagnostics.Record("12345678-1234-1234-1234-123456789abc", now,
                FailureDiagnostics.Feature.CAST, FailureDiagnostics.Entry.PAGE, FailureDiagnostics.Stage.START,
                FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.TIMEOUT,
                setOf(FailureDiagnostics.Evidence.CAPTURE_CONFIRMED), "4.0.1")
            FailureDiagnostics.record(context, record)
            block(FailureDiagnostics.report(context, now), now)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun assertBusinessFailure(report: JSONObject) {
        val record = report.getJSONObject("failureRecords").getJSONArray("records").getJSONObject(0)
        assertEquals("cast", record.getString("feature"))
        assertEquals("start", record.getString("stage"))
        assertEquals("failed", record.getString("outcome"))
        assertEquals("timeout", record.getString("reason"))
        assertEquals("timeout", record.getString("reasonCategory"))
    }
}
