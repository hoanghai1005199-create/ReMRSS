package top.zainzh.rearscreen

import android.os.Binder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Tests existing setting actions, the Compose setting and the user's FileProvider share path. */
@RunWith(AndroidJUnit4::class)
class DisplayFailureDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun s(key: String) = NativeStrings.get(compose.activity, key)

    @Test fun dpiReplyAndReadBackOutcomesReachTheExistingFileProviderShare() {
        val activity = compose.activity
        val previousReleased = field(activity, "taskServiceReleased") as Boolean
        val previousService = field(activity, "taskService")
        val taskServiceManager = field(TaskServiceManager::class.java, "INSTANCE")!!
        val previousManagerBinder = field(taskServiceManager, "binder")
        val binder = Binder()
        var currentDpi = 420
        val fakeService = java.lang.reflect.Proxy.newProxyInstance(
            ITaskService::class.java.classLoader, arrayOf(ITaskService::class.java)
        ) { _, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "setRearDpi" -> {
                    val requested = args!![0] as Int
                    if (requested == 420) currentDpi = requested
                    requested != 440
                }
                "getCurrentRearDpi" -> currentDpi
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        } as ITaskService
        try {
            // Keep the real action lifecycle active: released activities intentionally drop
            // callbacks. Seed the manager's already-owned connection with this live fake Binder
            // so bindTaskService() observes a ready service without connecting to the device.
            assertFalse(previousReleased)
            setField(taskServiceManager, "binder", binder)
            setField(activity, "taskService", fakeService)
            val before = displayRecords(activity).map { it.getString("operationId") }.toSet()
            assertEquals(true, runSettingAction("setRearDpi", mapOf("dpi" to 420)))
            // The setter accepts 430, but the fake intentionally keeps the actual value at 420.
            // The callback remains the setter reply while the ledger records read-back mismatch.
            assertEquals(true, runSettingAction("setRearDpi", mapOf("dpi" to 430)))
            assertEquals(false, runSettingAction("setRearDpi", mapOf("dpi" to 440)))

            val after = displayRecords(activity).filter { it.getString("operationId") !in before }
            assertEquals(3, after.size)
            val completed = after.single { it.getString("outcome") == "completed" }
            assertEquals("configuration_read_back", completed.getString("stage"))
            assertTrue(completed.getJSONArray("evidence").toString().contains("configuration_read_back_observed"))
            val mismatch = after.single { it.getString("reason") == "read_back_mismatch" }
            assertEquals("failed", mismatch.getString("outcome"))
            assertEquals("configuration_read_back", mismatch.getString("stage"))
            val rejected = after.single { it.getString("reason") == "configuration_rejected" }
            assertEquals("rejected", rejected.getString("outcome"))
            assertEquals("apply", rejected.getString("stage"))

            val report = shareReport()
            val exported = JSONObject(report).getJSONObject("failureRecords").getJSONArray("records")
            val shared = (0 until exported.length()).map(exported::getJSONObject)
                .filter { it.getString("operationId") in after.map { event -> event.getString("operationId") } }
            assertEquals(3, shared.size)
            assertTrue(report.contains("read_back_mismatch"))
            assertTrue(report.contains("configuration_rejected"))
            assertFalse(report.contains("wm density"))
        } finally {
            setField(activity, "taskService", previousService)
            setField(taskServiceManager, "binder", previousManagerBinder)
            setField(activity, "taskServiceReleased", previousReleased)
        }
    }

    @Test fun cameraAreaChoiceIsRecordedAsSavedNotAsDisplayed() {
        val activity = compose.activity
        val profile = RearCameraGapGeometry.supported(android.os.Build.DEVICE)
        if (profile == null) return // This device correctly disables the unsupported overlay control.
        val mode = RearCastMode.preferences(activity)
        val oldModePresent = mode.contains(RearCastMode.VIRTUAL)
        val oldMode = RearCastMode.useVirtual(activity)
        val prefs = RearCameraGapPreferences.preferences(activity)
        val oldPresent = prefs.contains(RearCameraGapPreferences.ENABLED)
        val oldValue = RearCameraGapPreferences.enabled(activity)
        val oldStatusPresent = prefs.contains(RearCameraGapPreferences.STATUS_ENABLED)
        val oldStatus = RearCameraGapPreferences.statusEnabled(activity)
        try {
            RearCastMode.setVirtual(activity, true)
            compose.onNodeWithContentDescription(s("screen_title")).performClick()
            compose.onNodeWithTag("home_list").performScrollToNode(hasTestTag("cast_settings_entry"))
            compose.onNodeWithTag("cast_settings_entry").performClick()
            compose.onNodeWithTag("rear_settings_10_list").performScrollToNode(hasText(s("camera_gap_battery_title")))
            val toggle = compose.onNode(hasText(s("camera_gap_battery_title")) and isToggleable())
            val before = displayRecords(activity).map { it.getString("operationId") }.toSet()
            toggle.performClick()
            compose.waitUntil(5_000) {
                displayRecords(activity).any { it.getString("operationId") !in before }
            }
            val record = displayRecords(activity).first { it.getString("operationId") !in before }
            assertEquals("configuration", record.getString("stage"))
            assertEquals("unconfirmed", record.getString("outcome"))
            assertEquals("configuration_saved_only", record.getString("reason"))
            assertTrue(record.getJSONArray("evidence").toString().contains("configuration_saved"))

            RearCastMode.setVirtual(activity, false)
            compose.waitForIdle()
            compose.onNodeWithTag("rear_settings_10_list").performScrollToNode(hasText(s("camera_status_title")))
            compose.onNode(hasText(s("camera_status_title")) and isToggleable()).performClick()
            compose.waitUntil(5_000) {
                displayRecords(activity).any {
                    it.getString("operationId") !in before && it.getString("reason") == "display_condition_unmet"
                }
            }
            val skipped = displayRecords(activity).first {
                it.getString("operationId") !in before && it.getString("reason") == "display_condition_unmet"
            }
            assertEquals("display_condition", skipped.getString("stage"))
            assertEquals("skipped", skipped.getString("outcome"))

            val report = shareReport()
            val shared = findRecord(report, record.getString("operationId"))
            assertEquals("unconfirmed", shared.getString("outcome"))
            val sharedSkipped = findRecord(report, skipped.getString("operationId"))
            assertEquals("display_condition_unmet", sharedSkipped.getString("reason"))
            assertFalse(record.getJSONArray("evidence").toString().contains("content_draw_traversal_observed"))
        } finally {
            mode.edit().apply { if (oldModePresent) putBoolean(RearCastMode.VIRTUAL, oldMode) else remove(RearCastMode.VIRTUAL) }.commit()
            prefs.edit().apply { if (oldPresent) putBoolean(RearCameraGapPreferences.ENABLED, oldValue) else remove(RearCameraGapPreferences.ENABLED) }.commit()
            prefs.edit().apply { if (oldStatusPresent) putBoolean(RearCameraGapPreferences.STATUS_ENABLED, oldStatus) else remove(RearCameraGapPreferences.STATUS_ENABLED) }.commit()
        }
    }

    private fun runSettingAction(method: String, arguments: Map<String, Any>): Any? {
        val finished = CountDownLatch(1)
        val value = AtomicReference<Any?>()
        val error = AtomicReference<String?>()
        compose.activity.runAction(method, arguments) { result, failure ->
            value.set(result); error.set(failure); finished.countDown()
        }
        assertTrue("$method did not return", finished.await(8, TimeUnit.SECONDS))
        assertNull(error.get())
        return value.get()
    }

    private fun displayRecords(context: android.content.Context): List<JSONObject> {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .filter { it.getString("feature") == "display" }
    }

    private fun shareReport(): String {
        compose.onNodeWithContentDescription(s("nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(s("diagnostics")))
        compose.onNodeWithText(s("diagnostics")).performClick()
        val shareLabel = compose.activity.getString(R.string.compat_share)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(shareLabel).fetchSemanticsNodes().isNotEmpty() }
        val file = File(compose.activity.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        file.delete()
        compose.onNodeWithText(shareLabel).performClick()
        compose.waitUntil(5_000) { file.isFile }
        val uri = androidx.core.content.FileProvider.getUriForFile(compose.activity,
            "${BuildConfig.APPLICATION_ID}.updates", file)
        return compose.activity.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
    }

    private fun findRecord(report: String, operationId: String): JSONObject {
        val records = JSONObject(report).getJSONObject("failureRecords").getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == operationId }
    }

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).let {
        it.isAccessible = true; it.get(target)
    }

    private fun field(type: Class<*>, name: String): Any? = type.getDeclaredField(name).let {
        it.isAccessible = true; it.get(null)
    }

    private fun setField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true; set(target, value) }
    }
}
