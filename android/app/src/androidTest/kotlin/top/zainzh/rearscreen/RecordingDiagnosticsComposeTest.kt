package top.zainzh.rearscreen

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Runs the real overlay start/stop/finalize path with only TaskService replies faked. */
@RunWith(AndroidJUnit4::class)
class RecordingDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = compose.activity
    private var priorOverlayMode = "default"
    private var service: ScreenRecordService? = null
    private var fake: FakeTaskService? = null

    @Before fun allowOverlayAndStartRecordingControls() {
        priorOverlayMode = Regex("SYSTEM_ALERT_WINDOW: (allow|ignore|deny|default|foreground)")
            .find(shell("appops get ${context.packageName} SYSTEM_ALERT_WINDOW"))
            ?.groupValues?.get(1) ?: "default"
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        instrumentation.runOnMainSync {
            context.startForegroundService(Intent(context, ScreenRecordService::class.java))
        }
        waitUntil { ScreenRecordService.isRunning() && currentService()?.let { field(it, "floatingView") != null } == true }
        service = currentService()
        fake = FakeTaskService()
        setField("taskService", fake!!.binder)
        // Give the existing identity facade a recent, valid display observation for this controlled fake.
        RearDisplay::class.java.getDeclaredField("selected").apply { isAccessible = true; setInt(null, 1) }
        RearDisplay::class.java.getDeclaredField("lastRead").apply {
            isAccessible = true; setLong(null, SystemClock.elapsedRealtime())
        }
    }

    @After fun cleanup() {
        context.stopService(Intent(context, ScreenRecordService::class.java))
        waitUntil { !ScreenRecordService.isRunning() }
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW $priorOverlayMode")
        instrumentation.runOnMainSync { MainActivity.getCurrentInstance()?.finish() }
    }

    @Test fun confirmedNonEmptySaveReachesExistingDiagnosticsShareAndFileProvider() {
        fake!!.saveExists.set(true)
        val operationIdsBefore = operationIds()
        startAndStopThroughOverlay()
        val record = awaitNewRecording(operationIdsBefore)
        assertEquals("tile", record.getString("entry"))
        assertEquals("save", record.getString("stage"))
        assertEquals("completed", record.getString("outcome"))

        val reportText = shareReport()
        val shared = findRecord(reportText, record.getString("operationId"))
        assertEquals("save", shared.getString("stage"))
        assertEquals("completed", shared.getString("outcome"))
        assertFalse(reportText.contains("/storage/emulated/0/Movies/"))
        assertFalse(reportText.contains("screenrecord-") )
    }

    @Test fun lostStopReplyRemainsUnconfirmedInExistingDiagnosticsShare() {
        fake!!.loseStopReply.set(true)
        val operationIdsBefore = operationIds()
        startAndStopThroughOverlay()
        val record = awaitNewRecording(operationIdsBefore)
        assertEquals("stop", record.getString("stage"))
        assertEquals("unconfirmed", record.getString("outcome"))
        assertEquals("unknown", record.getString("reason"))

        val reportText = shareReport()
        val shared = findRecord(reportText, record.getString("operationId"))
        assertEquals("stop", shared.getString("stage"))
        assertEquals("unconfirmed", shared.getString("outcome"))
    }

    private fun startAndStopThroughOverlay() {
        val toggle = (field(service!!, "floatingView") as android.view.View).findViewWithTag<android.view.View>("recording_toggle")
        instrumentation.runOnMainSync { toggle.performClick() }
        waitUntil { ScreenRecordService.currentPhase() == RecordingPhase.RECORDING }
        instrumentation.runOnMainSync { toggle.performClick() }
        waitUntil { ScreenRecordService.currentPhase() == RecordingPhase.SAVED || ScreenRecordService.currentPhase() == RecordingPhase.STOP_FAILED }
    }

    private fun shareReport(): String {
        val label = NativeStrings.get(context, "diagnostics")
        compose.onNodeWithContentDescription(NativeStrings.get(context, "nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(label))
        compose.onNodeWithText(label).performClick()
        val share = context.getString(R.string.compat_share)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(share).performClick()
        val reportFile = File(context.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        compose.waitUntil(5_000) { reportFile.isFile }
        val uri = androidx.core.content.FileProvider.getUriForFile(context,
            "${BuildConfig.APPLICATION_ID}.updates", reportFile)
        context.contentResolver.openInputStream(uri).use { input ->
            assertNotNull(input)
            val actual = input!!.bufferedReader().readText()
            assertTrue("FileProvider returned the same diagnostic report", actual.contains("failureRecords"))
            return actual
        }
    }

    private fun findRecord(reportText: String, operationId: String): JSONObject {
        val records = JSONObject(reportText).getJSONObject("failureRecords").getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == operationId }
    }

    private fun operationIds(): Set<String> {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject).map { it.getString("operationId") }.toSet()
    }

    private fun awaitNewRecording(previous: Set<String>): JSONObject {
        var match: JSONObject? = null
        compose.waitUntil(10_000) {
            val records = FailureDiagnostics.report(context).getJSONArray("records")
            match = (0 until records.length()).map(records::getJSONObject).firstOrNull {
                it.getString("feature") == "recording" && it.getString("operationId") !in previous
            }
            match != null
        }
        return requireNotNull(match)
    }

    private fun currentService() = ScreenRecordService::class.java.getDeclaredField("instance").let {
        it.isAccessible = true; it.get(null) as? ScreenRecordService
    }

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).let {
        it.isAccessible = true; it.get(target)
    }

    private fun setField(name: String, value: Any?) {
        ScreenRecordService::class.java.getDeclaredField(name).apply { isAccessible = true; set(service, value) }
    }

    private fun waitUntil(timeoutMs: Long = 8_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!condition() && SystemClock.uptimeMillis() < deadline) Thread.sleep(30)
        assertTrue("Recording operation did not reach its expected state", condition())
    }

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use { fd ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().readText()
    }

    private class FakeTaskService {
        val saveExists = AtomicBoolean(false)
        val loseStopReply = AtomicBoolean(false)
        private val stopped = AtomicBoolean(false)
        val binder: ITaskService = java.lang.reflect.Proxy.newProxyInstance(
            ITaskService::class.java.classLoader, arrayOf(ITaskService::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getRearPhysicalDisplayId" -> "1"
                "executeShellCommandWithResult" -> when {
                    (args?.get(0) as String).startsWith("command -v screenrecord") -> "/system/bin/screenrecord"
                    (args?.get(0) as String).startsWith("cat ") -> "4242"
                    else -> if (stopped.get()) "stopped" else "active"
                }
                "executeShellCommand" -> {
                    val command = args?.get(0) as String
                    if (command.contains("kill -")) {
                        if (loseStopReply.get()) throw android.os.RemoteException("reply unavailable")
                        stopped.set(true)
                    }
                    if (command.startsWith("test -s ")) saveExists.get()
                    else true
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        } as ITaskService
    }
}
