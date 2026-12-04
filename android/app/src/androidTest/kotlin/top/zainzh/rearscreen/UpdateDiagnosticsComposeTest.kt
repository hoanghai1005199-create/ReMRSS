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
        val activity = update.launchWithoutUiWait(false, true, false, false)
        waitForFixtureControl(activity, R.string.ui_download_update)
        clickFixtureControl(activity, R.string.ui_download_update)
        compose.waitUntil(15_000) { update.installer.get() != null }
        assertEquals(1, update.installs.get())
        clickFixtureControl(activity, R.string.ui_cancel)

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
        val activity = update.launchWithoutUiWait(false, true, false, true)
        waitForFixtureControl(activity, R.string.ui_download_update)
        clickFixtureControl(activity, R.string.ui_download_update)
        waitForFixtureControl(activity, R.string.ui_download_integrity_error)
        assertNull(update.installer.get())
        clickFixtureControl(activity, R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("verify", event.getString("stage"))
        assertEquals("rejected", event.getString("outcome"))
        assertEquals("validation_failed", event.getString("reason"))
        assertFalse(report.toString().contains("/download/"))
    }

    @Test fun missingInstallPermissionIsSharedAsAuthorizationRejection() {
        val activity = update.launchWithoutUiWait(false, false, false, false)
        waitForFixtureControl(activity, R.string.ui_download_update)
        clickFixtureControl(activity, R.string.ui_download_update)
        waitForFixtureControl(activity, R.string.ui_allow_install)
        clickFixtureControl(activity, R.string.ui_allow_install)
        compose.waitUntil(15_000) { update.permission.get() != null }
        assertNull(update.installer.get())
        clickFixtureControl(activity, R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("authorizing", event.getString("stage"))
        assertEquals("rejected", event.getString("outcome"))
        assertEquals("permission_denied", event.getString("reason"))
        assertNull(update.installer.get())
    }

    @Test fun manualCheckHasItsOwnEntryInSharedReport() {
        val activity = update.launchWithoutUiWait(false, true, false, false)
        waitForFixtureControl(activity, R.string.ui_download_update)
        clickFixtureControl(activity, R.string.ui_cancel)
        instrumentation.runOnMainSync { activity.checkForUpdates() }
        waitForFixtureControl(activity, R.string.ui_download_update)
        clickFixtureControl(activity, R.string.ui_cancel)

        val report = openAndShareFromMainActivity(activity)
        val event = lastUpdateRecord(report)
        assertEquals("update_manual", event.getString("entry"))
        assertEquals("check", event.getString("stage"))
        assertEquals("completed", event.getString("outcome"))
    }

    private fun waitForFixtureControl(activity: FixtureUpdateActivity, resource: Int) {
        val label = activity.getString(resource)
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (failure: Throwable) {
            throw AssertionError("Update fixture control not visible: ${fixtureUiSummary(activity)}")
        }
    }

    private fun clickFixtureControl(activity: FixtureUpdateActivity, resource: Int) {
        waitForFixtureControl(activity, resource)
        compose.onNodeWithText(activity.getString(resource)).assertIsDisplayed().performClick()
    }

    private fun fixtureUiSummary(activity: FixtureUpdateActivity): String {
        val allowedResources = listOf(
            R.string.ui_download_update, R.string.ui_downloading_update, R.string.ui_install_update,
            R.string.ui_allow_install, R.string.ui_download_failed, R.string.ui_download_integrity_error,
            R.string.ui_retry, R.string.ui_cancel, R.string.ui_check_updates,
        )
        val root = instrumentation.uiAutomation.rootInActiveWindow
        val visible = allowedResources.map(activity::getString).filter { expected ->
            fun contains(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.text?.toString() == expected || node.contentDescription?.toString() == expected) return true
                return (0 until node.childCount).any { contains(node.getChild(it)) }
            }
            contains(root)
        }
        val phase = runCatching { update.session(activity).task.state().phase.name }.getOrDefault("unavailable")
        return "activity=${activity.javaClass.simpleName}, phase=$phase, visibleKnownControls=$visible"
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
