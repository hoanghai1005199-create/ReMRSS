package top.zainzh.rearscreen

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.util.Base64
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Two selectors run on the same installation, with the app process force-stopped between them. */
@RunWith(AndroidJUnit4::class)
class DiagnosticsProcessRestartTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var service: TestChargingService? = null
    private var originalPrefs: Map<String, *>? = null

    @Test fun writeEvidence() {
        val context = compose.activity
        val appContext = context.applicationContext
        val wallpaperOperationId = UUID.randomUUID().toString()
        val invalidArchive = File(context.cacheDir, "restart-fixture-invalid-wallpaper.zip")
            .apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val grid = AiRearGrid().bind(0, "example.app/example.app.MainActivity")
        val viewport = AiRearWallpaperArchive.Viewport(976, 596, 0, 0, 0, 0)
        val failure = try {
            AiRearWallpaperArchive.write(invalidArchive, ByteArrayOutputStream(), viewport, grid,
                mapOf("example.app/example.app.MainActivity" to AiRearWallpaperArchive.Badge("Example")),
                AiRearWallpaperArchive.Badge("All"), null,
                AiRearWallpaperArchive.Activation(BuildConfig.APPLICATION_ID,
                    AiRearWallpaperActivationActivity::class.java.name, "0123456789abcdef0123456789abcdef"))
            fail("The invalid wallpaper archive must be rejected before any write")
            return
        } catch (expected: AiRearWallpaperArchive.UnsupportedFormat) {
            expected
        }
        assertTrue("The real typed candidate rejection records a safe diagnostic outcome",
            FailureDiagnostics.recordWallpaperFormatRejected(appContext, wallpaperOperationId, failure))

        val prefs = context.getSharedPreferences("mrss_settings", Context.MODE_PRIVATE)
        originalPrefs = prefs.all
        prefs.edit().putBoolean("charging_animation_enabled", false).commit()
        service = TestChargingService(appContext)
        set(service, ChargingService::class.java, "prefs", prefs)
        set(null, ChargingService::class.java, "instance", service)
        val previous = operationIds(appContext)
        val receiver = ChargingService::class.java.getDeclaredField("batteryReceiver").let {
            it.isAccessible = true
            it.get(service) as android.content.BroadcastReceiver
        }
        instrumentation.runOnMainSync { receiver.onReceive(context, Intent(Intent.ACTION_POWER_CONNECTED)) }
        val chargingRecord = waitForPolicySkip(appContext, previous)
        val testState = appContext.getSharedPreferences("diagnostics-restart-fixture", Context.MODE_PRIVATE)
        assertTrue("The app-owned test fixture state must persist before the process is stopped",
            testState.edit().putString("wallpaperOperationId", wallpaperOperationId)
                .putString("chargingOperationId", chargingRecord.getString("operationId"))
                .putInt("writerProcessId", Process.myPid()).commit())
        assertNotEquals("The wallpaper and charging records are independent operations",
            wallpaperOperationId, chargingRecord.getString("operationId"))
    }

    @Test fun shareAndCopyEvidence() {
        val state = compose.activity.applicationContext.getSharedPreferences("diagnostics-restart-fixture", Context.MODE_PRIVATE)
        val writerProcessId = state.getInt("writerProcessId", -1)
        assertTrue("The second stage must run after the app process was stopped and restarted",
            writerProcessId > 0 && writerProcessId != Process.myPid())
        val wallpaperId = requireNotNull(state.getString("wallpaperOperationId", null))
        val chargingId = requireNotNull(state.getString("chargingOperationId", null))
        val ui = DiagnosticsReportUi(compose, compose.activity)
        ui.openDiagnostics()
        val copied = ui.copyReport()
        val shared = ui.openAndShareReport()
        assertSameEvidenceAfterRestart(copied, wallpaperId, chargingId)
        assertSameEvidenceAfterRestart(shared, wallpaperId, chargingId)

        val failureRecords = shared.getJSONObject("failureRecords")
        assertEquals(72, failureRecords.getInt("windowHours"))
        assertTrue(failureRecords.getLong("coverageStartMs") > 0)
        assertTrue(failureRecords.getLong("coverageEndMs") >= failureRecords.getLong("coverageStartMs"))
        assertTrue("Offline, unobserved feature gaps remain explicit",
            failureRecords.getJSONArray("unobservedFeatures").length() > 0)
        assertTrue("Known report gaps are not hidden", failureRecords.getJSONArray("knownGaps").length() > 0)
        val knownGaps = failureRecords.getJSONArray("knownGaps")
        assertTrue((0 until knownGaps.length()).map(knownGaps::getString)
            .contains("control_service_snapshot_unavailable"))
        val exported = shared.toString()
        for (forbidden in listOf("restart-fixture-invalid-wallpaper.zip", "example.app",
            File(compose.activity.cacheDir, "restart-fixture-invalid-wallpaper.zip").absolutePath, "PRIVATE_TEST")) {
            assertFalse("The exported report excludes test paths, module content, and private payloads", exported.contains(forbidden))
        }
        instrumentation.addResults(Bundle().apply {
            putString("diagnostics-process-restart-report-base64",
                Base64.encodeToString(shared.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        })
    }

    @After fun cleanup() {
        service?.let { chargingService ->
            (chargingService.javaClass.superclass!!.getDeclaredField("worker").apply { isAccessible = true }
                .get(chargingService) as java.util.concurrent.ExecutorService).shutdownNow()
            set(null, ChargingService::class.java, "instance", null)
        }
        if (originalPrefs != null) {
            val prefs = compose.activity.getSharedPreferences("mrss_settings", Context.MODE_PRIVATE)
            val edit = prefs.edit().clear()
            originalPrefs!!.forEach { (key, value) ->
                when (value) {
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is String -> edit.putString(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            edit.commit()
        }
    }

    private fun assertSameEvidenceAfterRestart(report: JSONObject, wallpaperId: String, chargingId: String) {
        val root = report.getJSONObject("failureRecords")
        val records = root.getJSONArray("records")
        val byId = (0 until records.length()).map(records::getJSONObject).associateBy { it.getString("operationId") }
        val wallpaper = requireNotNull(byId[wallpaperId])
        assertEquals("wallpaper", wallpaper.getString("feature"))
        assertEquals("candidate_format_validation", wallpaper.getString("stage"))
        assertEquals("rejected", wallpaper.getString("outcome"))
        assertEquals("unsupported_archive", wallpaper.getString("reason"))
        val wallpaperEvidence = wallpaper.getJSONArray("evidence")
        assertTrue((0 until wallpaperEvidence.length()).map(wallpaperEvidence::getString)
            .contains("source_not_written"))
        val charging = requireNotNull(byId[chargingId])
        assertEquals("charging", charging.getString("feature"))
        assertEquals("background", charging.getString("entry"))
        assertEquals("triggered", charging.getString("stage"))
        assertEquals("skipped", charging.getString("outcome"))
        assertEquals("policy_disabled", charging.getString("reason"))
    }

    private fun operationIds(context: Context): Set<String> {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject).map { it.getString("operationId") }.toSet()
    }

    private fun waitForPolicySkip(context: Context, previous: Set<String>): JSONObject {
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            val records = FailureDiagnostics.report(context).getJSONArray("records")
            val match = (0 until records.length()).map(records::getJSONObject).firstOrNull {
                it.getString("feature") == "charging" && it.getString("stage") == "triggered"
                    && it.getString("outcome") == "skipped" && it.getString("reason") == "policy_disabled"
                    && it.getString("operationId") !in previous
            }
            if (match != null) return match
            Thread.sleep(20)
        }
        error("The actual charging receiver did not persist its policy skip")
    }

    private class TestChargingService(base: Context) : ChargingService() {
        init { attachBaseContext(base) }
    }

    private fun set(target: Any?, owner: Class<*>, name: String, value: Any?) {
        owner.getDeclaredField(name).apply { isAccessible = true; set(target, value) }
    }
}
