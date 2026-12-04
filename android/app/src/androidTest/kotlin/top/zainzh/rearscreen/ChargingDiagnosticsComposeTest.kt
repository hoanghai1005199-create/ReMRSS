package top.zainzh.rearscreen

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Ticket-specific backend-to-share path; kept independent from the shared compatibility fixture. */
@RunWith(AndroidJUnit4::class)
class ChargingDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var service: TestChargingService? = null
    private var originalPrefs: Map<String, *>? = null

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

    @Test fun actualChargingReceiverResultReachesExistingShareAndFileProvider() {
        val context = compose.activity
        val prefs = context.getSharedPreferences("mrss_settings", Context.MODE_PRIVATE)
        originalPrefs = prefs.all
        prefs.edit().putBoolean("charging_animation_enabled", false).commit()
        val appContext = context.applicationContext
        val previousOperationIds = operationIds(appContext)
        service = TestChargingService(appContext)
        set(service, ChargingService::class.java, "prefs", prefs)
        set(null, ChargingService::class.java, "instance", service)
        val receiver = ChargingService::class.java.getDeclaredField("batteryReceiver").let {
            it.isAccessible = true
            it.get(service) as android.content.BroadcastReceiver
        }
        instrumentation.runOnMainSync {
            receiver.onReceive(context, Intent(Intent.ACTION_POWER_CONNECTED))
        }
        compose.waitUntil(3_000) {
            newPolicySkipRecord(appContext, previousOperationIds) != null
        }
        val operationId = requireNotNull(newPolicySkipRecord(appContext, previousOperationIds))
            .getString("operationId")

        val diagnosticsLabel = NativeStrings.get(context, "diagnostics")
        compose.onNodeWithContentDescription(NativeStrings.get(context, "nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(diagnosticsLabel))
        compose.onNodeWithText(diagnosticsLabel).performClick()
        val shareLabel = context.getString(R.string.compat_share)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(shareLabel).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(shareLabel).assertIsDisplayed().performClick()

        val reportFile = File(context.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        compose.waitUntil(5_000) { reportFile.isFile }
        val report = JSONObject(reportFile.readText())
        val records = report.getJSONObject("failureRecords").getJSONArray("records")
        val record = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == operationId }
        assertEquals("background", record.getString("entry"))
        assertEquals("triggered", record.getString("stage"))
        assertEquals("skipped", record.getString("outcome"))
        assertEquals("policy_disabled", record.getString("reason"))
        val uri = androidx.core.content.FileProvider.getUriForFile(context,
            "${BuildConfig.APPLICATION_ID}.updates", reportFile)
        context.contentResolver.openInputStream(uri).use { input ->
            assertNotNull(input)
            val shared = JSONObject(input!!.bufferedReader().readText())
            val sharedRecords = shared.getJSONObject("failureRecords").getJSONArray("records")
            assertTrue((0 until sharedRecords.length()).map(sharedRecords::getJSONObject)
                .any { it.getString("operationId") == operationId })
        }
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
    }

    private class TestChargingService(base: Context) : ChargingService() {
        init { attachBaseContext(base) }
    }

    private fun operationIds(context: Context): Set<String> {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .map { it.getString("operationId") }.toSet()
    }

    private fun newPolicySkipRecord(context: Context, previousOperationIds: Set<String>): JSONObject? {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject).firstOrNull {
            it.getString("feature") == "charging"
                    && it.getString("stage") == "triggered"
                    && it.getString("outcome") == "skipped"
                    && it.getString("reason") == "policy_disabled"
                    && it.getString("operationId") !in previousOperationIds
        }
    }

    private fun set(target: Any?, owner: Class<*>, name: String, value: Any?) {
        owner.getDeclaredField(name).apply { isAccessible = true; set(target, value) }
    }
}
