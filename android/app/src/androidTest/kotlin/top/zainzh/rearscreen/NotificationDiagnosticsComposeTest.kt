package top.zainzh.rearscreen

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun s(key: String) = NativeStrings.get(compose.activity, key)

    private class ListenerHarness : NotificationService() {
        fun attach(context: Context) = attachBaseContext(context)
        override fun closeNotificationDisplaysForServiceOff() = Unit
        fun deliverObservedCallback() = onNotificationPosted(null)
        fun persistQueuedCounts() = flushNotificationDiagnostics()
    }

    @Test fun disabledListenerCallbackAppearsInExistingShareWithoutNotificationData() {
        val ledger = java.io.File(compose.activity.noBackupFilesDir, "feature-diagnostics.json")
        val priorLedger = ledger.takeIf { it.exists() }?.readBytes()
        val settings = compose.activity.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val key = "flutter.notification_service_enabled"
        val hadValue = settings.contains(key)
        val previous = settings.getBoolean(key, false)
        try {
            settings.edit().putBoolean(key, false).commit()
            ledger.delete()
            val listener = ListenerHarness().apply { attach(compose.activity) }
            listener.deliverObservedCallback()
            listener.persistQueuedCounts()

            compose.onNodeWithContentDescription(s("nav_settings")).performClick()
            compose.onNodeWithTag("settings_list").performScrollToNode(hasText(s("diagnostics")))
            val diagnostic = compose.onNodeWithText(s("diagnostics"))
            val bottom = diagnostic.fetchSemanticsNode().boundsInRoot.bottom
            val top = compose.onNodeWithContentDescription(s("screen_title")).fetchSemanticsNode().boundsInRoot.top
            if (bottom > top - 16f) compose.onNodeWithTag("settings_list")
                .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, bottom - top + 32f) }
            diagnostic.performClick()
            val share = compose.activity.getString(R.string.compat_share)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isNotEmpty() }
            val file = java.io.File(compose.activity.cacheDir, "diagnostics/Yingqiao-compatibility.json")
            file.delete()
            compose.onNodeWithText(share).performClick()
            compose.waitUntil(5_000) { file.exists() }
            val uri = androidx.core.content.FileProvider.getUriForFile(
                compose.activity, "${BuildConfig.APPLICATION_ID}.updates", file)
            val report = compose.activity.contentResolver.openInputStream(uri)!!.bufferedReader().use {
                JSONObject(it.readText())
            }
            val aggregates = report.getJSONObject("failureRecords").getJSONArray("aggregates")
            val events = (0 until aggregates.length()).map(aggregates::getJSONObject)
            assertEquals(1, events.sumOf { if (it.getString("reason") == "policy_disabled") it.getInt("count") else 0 })
            assertEquals(1, events.filter { it.getString("reason") == "notification_callback" }
                .sumOf { it.getInt("count") })
            assertFalse(report.toString().contains("notificationContent"))
            assertFalse(report.toString().contains("notificationKey"))
        } finally {
            val editor = settings.edit()
            if (hadValue) editor.putBoolean(key, previous) else editor.remove(key)
            editor.commit()
            if (priorLedger == null) ledger.delete() else ledger.writeBytes(priorLedger)
        }
    }
}
