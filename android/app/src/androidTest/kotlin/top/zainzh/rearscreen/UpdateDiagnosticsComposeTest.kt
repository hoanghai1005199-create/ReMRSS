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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
        val event = updateRecord(report, "update_manual", "handoff")
        assertEquals("update_manual", event.getString("entry"))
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
        val event = updateRecord(report, "update_manual", "verify")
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
        val event = updateRecord(report, "update_manual", "authorizing")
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
        val event = updateRecord(report, "update_manual", "check")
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

    private fun updateRecord(report: JSONObject, entry: String, stage: String): JSONObject {
        val records = report.getJSONObject("failureRecords").getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .filter {
                it.optString("feature") == "update" && it.optString("entry") == entry
                    && it.optString("stage") == stage
            }.maxByOrNull { it.optLong("timestampMs") }
            ?: error("The shared report must include update entry=$entry stage=$stage")
    }

    @Test fun manualTakeoverKeepsAutomaticCheckProvenanceAndWritesCompletion() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val attempts = AtomicInteger()
        val major = BuildConfig.VERSION_NAME.substringBefore('.').toInt() + 2
        val fetcher = object : ReleaseUpdateChecker.Fetcher {
            override fun fetch(): ReleaseUpdateChecker.Response {
                attempts.incrementAndGet()
                started.countDown()
                if (!release.await(15, TimeUnit.SECONDS)) throw IOException("Injected update check was not released")
                return ReleaseUpdateChecker.Response(200,
                    ReleaseUpdateCheckerTest.release("v$major.0.0"))
            }
        }
        val previousIds = updateOperationIds(instrumentation.targetContext)
        var controller: UpdateDialogController? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    lateinit var activity: MainActivity
                    scenario.onActivity { activity = it }
                    scenario.onActivity { controller = createUpdateController(activity, fetcher) }

                    compose.waitUntil(5_000) { attempts.get() == 1 && started.count == 0L }
                    val pending = updateRecordByIdNotIn(instrumentation.targetContext, previousIds)
                    assertEquals("update_automatic", pending.getString("entry"))
                    assertEquals("check", pending.getString("stage"))
                    assertEquals("unconfirmed", pending.getString("outcome"))

                    compose.runOnIdle { requireNotNull(controller).checkManually() }
                    assertTrue(compose.runOnIdle { requireNotNull(controller).isManualCheckInProgress })
                    release.countDown()
                    compose.waitUntil(5_000) { !requireNotNull(controller).isChecking }

                    val completed = updateRecordById(instrumentation.targetContext, pending.getString("operationId"))
                    assertEquals("update_automatic", completed.getString("entry"))
                    assertEquals("check", completed.getString("stage"))
                    assertEquals("completed", completed.getString("outcome"))
                    assertEquals("The manual takeover must reuse the automatic request", 1, attempts.get())
                } finally {
                    release.countDown()
                    controller?.let { activeController -> scenario.onActivity { activeController.destroy(false) } }
                }
            }
        } finally {
            release.countDown()
        }
    }

    private fun createUpdateController(activity: MainActivity, fetcher: ReleaseUpdateChecker.Fetcher): UpdateDialogController {
        val field = MainActivity::class.java.getDeclaredField("nativeUi").apply { isAccessible = true }
        (field.get(activity) as SettingsController).destroy()
        activity.viewModelStore.clear()
        return UpdateDialogController(activity, null, ReleaseUpdateChecker(fetcher), true, false, Runnable {},
            java.util.function.BooleanSupplier { false }).also {
            activity.setContentView(it.view)
            it.onResume(true)
        }
    }

    private fun updateOperationIds(context: android.content.Context): Set<String> {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .filter { it.optString("feature") == "update" }
            .map { it.getString("operationId") }.toSet()
    }

    private fun updateRecordByIdNotIn(context: android.content.Context, excluded: Set<String>): JSONObject {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .first { it.optString("feature") == "update" && it.getString("operationId") !in excluded }
    }

    private fun updateRecordById(context: android.content.Context, operationId: String): JSONObject {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == operationId }
    }
}
