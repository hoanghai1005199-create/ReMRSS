package top.zainzh.rearscreen

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real update outcomes, then opens the persisted report through the Compose settings UI. */
@RunWith(AndroidJUnit4::class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 26)
class UpdateDiagnosticsComposeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var update: UpdateDownloadUiTest

    @Before fun prepareUpdateFixture() {
        update = UpdateDownloadUiTest()
        update.prepare()
    }

    @After fun cleanupUpdateFixture() {
        if (::update.isInitialized) update.cleanup()
    }

    @Test fun verifiedUpdateIsSharedAsSystemHandoffNotInstalled() {
        val activity = update.launch(false, true, false, false)
        update.click(R.string.ui_download_update)
        update.waitFor { update.installer.get() != null }
        assertEquals(1, update.installs.get())
        update.click(R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("update_automatic", event.getString("entry"))
        assertEquals("handoff", event.getString("stage"))
        assertEquals("completed", event.getString("outcome"))
        assertFalse("System handoff must not claim an installation result", event.has("installed"))
        assertFalse(report.toString().contains("/download/"))
        assertFalse(report.toString().contains("fixture_file"))
    }

    @Test fun hashFailureIsSharedAsVerificationRejection() {
        val activity = update.launch(false, true, false, true)
        update.click(R.string.ui_download_update)
        update.waitText(R.string.ui_download_integrity_error)
        assertNull(update.installer.get())
        update.click(R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("verify", event.getString("stage"))
        assertEquals("rejected", event.getString("outcome"))
        assertEquals("validation_failed", event.getString("reason"))
        assertFalse(report.toString().contains("/download/"))
    }

    @Test fun missingInstallPermissionIsSharedAsAuthorizationRejection() {
        val activity = update.launch(false, false, false, false)
        update.click(R.string.ui_download_update)
        update.waitText(R.string.ui_allow_install)
        update.click(R.string.ui_allow_install)
        update.waitFor { update.permission.get() != null }
        assertNull(update.installer.get())
        update.click(R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("authorizing", event.getString("stage"))
        assertEquals("rejected", event.getString("outcome"))
        assertEquals("permission_denied", event.getString("reason"))
        assertNull(update.installer.get())
    }

    @Test fun manualCheckHasItsOwnEntryInSharedReport() {
        val activity = update.launch(false, true, false, false)
        update.click(R.string.ui_cancel)
        instrumentation.runOnMainSync { activity.checkForUpdates() }
        update.waitText(R.string.ui_download_update)
        update.click(R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("update_manual", event.getString("entry"))
        assertEquals("check", event.getString("stage"))
        assertEquals("completed", event.getString("outcome"))
    }

    private fun openAndShareFromMainActivity(updateActivity: FixtureUpdateActivity): JSONObject {
        instrumentation.runOnMainSync { updateActivity.finish() }
        var report: JSONObject? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            compose.waitForIdle()
            report = DiagnosticsReportUi(compose, activity).openAndShareReport()
        }
        return requireNotNull(report)
    }

    private fun lastUpdateRecord(report: JSONObject): JSONObject {
        val records = report.getJSONObject("failureRecords").getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .lastOrNull { it.optString("feature") == "update" }
            ?: error("The shared report must include the update operation")
    }
}
