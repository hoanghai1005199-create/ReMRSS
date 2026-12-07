package top.zainzh.rearscreen

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.content.FileProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CastDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private class RequestPort : PhysicalCastRequestFlow.Port {
        override fun prepare() = Unit
        override fun launchAndObserve(attempt: Int) = "sample.target:41"
        override fun moveToRear(taskId: Int) = PhysicalCastRequestFlow.MoveAttempt.VERIFIED
        override fun projectionCommitted(taskId: Int, packageName: String) = Unit
        override fun disableLauncher(target: PhysicalCastRequestFlow.Target) = Unit
        override fun startKeeper(packageTask: String) = true
        override fun rollbackPreparation() = Unit
        override fun postCommitFailure(failure: Exception) = Unit
    }

    @Test fun requestSuccessAndConfirmedBusyGateReachTheExistingShareFileProvider() {
        val context = compose.activity
        val successId = CastFailureDiagnostics.newOperationId()
        val busyId = CastFailureDiagnostics.newOperationId()
        val unknownId = CastFailureDiagnostics.newOperationId()
        val success = PhysicalCastRequestFlow.prepareAndHandoff(
            PhysicalCastRequestFlow.Target("sample.target", 41), RequestPort())
        val busy = RearDisplayCastOccupancy.evaluate(
            RearDisplayCastOccupancy.Snapshot(android.view.Display.DEFAULT_DISPLAY + 1,
                android.view.Display.STATE_ON,
                listOf(RearDisplayCastOccupancy.Task(42, "sample.foreign", "sample.foreign",
                    true, true, false)), "activity_task", null),
            context.packageName) { _, _ -> false }
        val unknown = RearDisplayCastOccupancy.evaluate(
            RearDisplayCastOccupancy.Snapshot(android.view.Display.DEFAULT_DISPLAY + 1,
                android.view.Display.STATE_ON,
                listOf(RearDisplayCastOccupancy.Task(43, null, null, true, true, false)),
                "activity_task", null), context.packageName) { _, _ -> false }

        CastFailureDiagnostics.record(context, successId, FailureDiagnostics.Entry.URI,
            FailureDiagnostics.Stage.TRIGGERED, FailureDiagnostics.Outcome.UNCONFIRMED,
            FailureDiagnostics.Reason.UNKNOWN, FailureDiagnostics.CastMode.DIRECT)
        CastFailureDiagnostics.recordPhysicalRequest(context, successId, FailureDiagnostics.Entry.URI,
            FailureDiagnostics.CastMode.DIRECT, success)
        CastFailureDiagnostics.record(context, successId, FailureDiagnostics.Entry.URI,
            FailureDiagnostics.Stage.HANDOFF, FailureDiagnostics.Outcome.COMPLETED,
            FailureDiagnostics.Reason.UNKNOWN, null, null)
        CastFailureDiagnostics.recordOccupancyGate(context, busyId, FailureDiagnostics.Entry.TILE,
            FailureDiagnostics.CastMode.DIRECT, FailureDiagnostics.CastMode.DIRECT, busy)
        CastFailureDiagnostics.recordOccupancyGate(context, unknownId, FailureDiagnostics.Entry.URI,
            FailureDiagnostics.CastMode.DIRECT, FailureDiagnostics.CastMode.DIRECT, unknown)

        val records = FailureDiagnostics.report(context).getJSONArray("records")
        val successRecord = (0 until records.length()).map(records::getJSONObject)
            .single { it.getString("operationId") == successId }
        assertEquals("cast", successRecord.getString("feature"))
        assertEquals("uri", successRecord.getString("entry"))
        assertEquals("completed", successRecord.getString("outcome"))
        assertEquals("direct", successRecord.getString("selectedCastMode"))
        assertEquals("direct", successRecord.getString("actualCastMode"))

        val busyRecord = (0 until records.length()).map(records::getJSONObject)
            .single { it.getString("operationId") == busyId }
        assertEquals("tile", busyRecord.getString("entry"))
        assertEquals("prepare", busyRecord.getString("stage"))
        assertEquals("rejected", busyRecord.getString("outcome"))
        assertEquals("resource_busy", busyRecord.getString("reason"))
        assertEquals("direct", busyRecord.getString("actualCastMode"))
        assertFalse("report must not identify the occupied application", busyRecord.has("occupant"))

        val unknownRecord = (0 until records.length()).map(records::getJSONObject)
            .single { it.getString("operationId") == unknownId }
        assertEquals("unconfirmed", unknownRecord.getString("outcome"))
        assertEquals("occupancy_unknown", unknownRecord.getString("reason"))

        compose.onNodeWithContentDescription(NativeStrings.get(context, "nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(NativeStrings.get(context, "diagnostics")))
        compose.onNodeWithText(NativeStrings.get(context, "diagnostics")).performClick()
        val share = context.getString(R.string.compat_share)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isNotEmpty() }
        val reportFile = java.io.File(context.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        reportFile.delete()
        compose.onNodeWithText(share).performClick()
        compose.waitUntil(5_000) { reportFile.isFile }
        val shared = JSONObject(reportFile.readText()).getJSONObject("failureRecords").getJSONArray("records")
        val sharedRecords = (0 until shared.length()).map(shared::getJSONObject)
        assertEquals("completed", sharedRecords.single { it.getString("operationId") == successId }.getString("outcome"))
        assertEquals("resource_busy", sharedRecords.single { it.getString("operationId") == busyId }.getString("reason"))
        assertEquals("occupancy_unknown", sharedRecords.single { it.getString("operationId") == unknownId }.getString("reason"))
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.updates", reportFile)
        context.contentResolver.openInputStream(uri).use { input ->
            assertNotNull(input)
            val throughProvider = JSONObject(input!!.bufferedReader().readText())
                .getJSONObject("failureRecords").getJSONArray("records")
            assertEquals("rejected", (0 until throughProvider.length()).map(throughProvider::getJSONObject)
                .single { it.getString("operationId") == busyId }.getString("outcome"))
            assertEquals("unconfirmed", (0 until throughProvider.length()).map(throughProvider::getJSONObject)
                .single { it.getString("operationId") == unknownId }.getString("outcome"))
        }
        assertFalse(reportFile.readText().contains("sample.target"))
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input keyevent KEYCODE_BACK").close()
    }
}
