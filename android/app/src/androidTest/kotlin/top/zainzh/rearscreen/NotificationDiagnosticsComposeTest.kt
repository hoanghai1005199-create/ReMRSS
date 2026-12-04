package top.zainzh.rearscreen

import android.content.Context
import android.app.Notification
import android.os.Binder
import android.os.Process
import android.os.UserHandle
import android.service.notification.StatusBarNotification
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
        fun deliver(notification: StatusBarNotification) = onNotificationPosted(notification)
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
            val postedAt = System.currentTimeMillis()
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
            val callbacks = events.single { it.getString("reason") == "notification_callback" }
            assertEquals(1, callbacks.getInt("count"))
            assertEquals(callbacks.getLong("windowStartMs"), callbacks.getLong("windowEndMs"))
            assertEquals(callbacks.getLong("windowStartMs") / FailureDiagnostics.AGGREGATE_WINDOW_MS
                    * FailureDiagnostics.AGGREGATE_WINDOW_MS,
                callbacks.getLong("bucketStartMs"))
            assertTrue(callbacks.getLong("windowStartMs") >= postedAt)
            assertTrue(callbacks.getLong("windowEndMs") <= System.currentTimeMillis())
            assertFalse(report.toString().contains("notificationContent"))
            assertFalse(report.toString().contains("notificationKey"))
        } finally {
            val editor = settings.edit()
            if (hadValue) editor.putBoolean(key, previous) else editor.remove(key)
            editor.commit()
            if (priorLedger == null) ledger.delete() else ledger.writeBytes(priorLedger)
        }
    }

    @Test fun selectedNotificationLaunchFailureReachesExistingShareAndFileProvider() {
        val context = compose.activity
        val mrssSettings = context.getSharedPreferences("mrss_settings", Context.MODE_PRIVATE)
        val flutterSettings = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val originalMrss = mrssSettings.all
        val enabledKey = "flutter.notification_service_enabled"
        val hadEnabled = flutterSettings.contains(enabledKey)
        val originalEnabled = flutterSettings.getBoolean(enabledKey, false)
        val sourcePackage = "com.example.notification.fixture"
        val titleSecret = "NO_EXPORT_TITLE_notification_fixture"
        val textSecret = "NO_EXPORT_TEXT_notification_fixture"
        var listener: ListenerHarness? = null
        try {
            flutterSettings.edit().putBoolean(enabledKey, true).commit()
            mrssSettings.edit()
                .putStringSet("notification_selected_apps", setOf(sourcePackage))
                .putBoolean("notification_follow_dnd_mode", false)
                .putBoolean("notification_only_when_locked", false)
                .commit()

            val service = ListenerHarness().apply { attach(context.applicationContext) }
            listener = service
            setField(service, NotificationService::class.java, "prefs", mrssSettings)
            val binder = Binder()
            val launchRejected = java.util.concurrent.atomic.AtomicBoolean()
            val proxy = java.lang.reflect.Proxy.newProxyInstance(
                ITaskService::class.java.classLoader, arrayOf(ITaskService::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "asBinder" -> binder
                    "getRearDisplayState" -> "{\"selectedId\":2,\"reason\":\"notification-test\"}"
                    "getForegroundAppOnDisplay" -> null
                    // RearAnimationDisplay.prepare may issue a wake request. The launch command
                    // is the injected rejection that the listener must report as a real failure.
                    "executeShellCommand" -> {
                        val command = args?.firstOrNull()?.toString().orEmpty()
                        if (command.startsWith("am start ") && command.contains("RearScreenNotificationActivity"))
                            launchRejected.set(true)
                        false
                    }
                    "executeShellCommandWithResult" -> null
                    "toString" -> "NotificationLaunchFailureFake"
                    "hashCode" -> System.identityHashCode(binder)
                    "equals" -> false
                    else -> when (method.returnType) {
                        java.lang.Boolean.TYPE -> false
                        java.lang.Integer.TYPE -> 0
                        java.lang.Long.TYPE -> 0L
                        java.lang.Float.TYPE -> 0f
                        java.lang.Double.TYPE -> 0.0
                        else -> null
                    }
                }
            } as ITaskService
            setField(service, NotificationService::class.java, "taskService", proxy)
            setField(service, NotificationService::class.java, "instance", service)
            RearCastNotification.attach(null)
            RearDisplay.attach(proxy)

            val beforeIds = operationIds(context)
            val postedAt = System.currentTimeMillis()
            val notification = Notification.Builder(context, "diagnostics-test")
                .setContentTitle(titleSecret).setContentText(textSecret).build()
            val statusBarNotification = StatusBarNotification(sourcePackage, sourcePackage, 77, "fixture",
                Process.myUid(), Process.myPid(), 0, notification, UserHandle.getUserHandleForUid(Process.myUid()),
                postedAt)
            val notificationKey = statusBarNotification.key
            service.deliver(statusBarNotification)

            compose.waitUntil(8_000) { findNewDisplayFailure(context, beforeIds) != null }
            val failure = requireNotNull(findNewDisplayFailure(context, beforeIds))
            val operationId = failure.getString("operationId")
            assertEquals("notification", failure.getString("feature"))
            assertEquals("background", failure.getString("entry"))
            assertEquals("render", failure.getString("stage"))
            assertEquals("failed", failure.getString("outcome"))
            assertEquals("notification_display_failed", failure.getString("reason"))
            assertTrue("the fake must reject the actual notification Activity launch", launchRejected.get())

            openDiagnostics()
            val share = context.getString(R.string.compat_share)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isNotEmpty() }
            val reportFile = java.io.File(context.cacheDir, "diagnostics/Yingqiao-compatibility.json")
            reportFile.delete()
            compose.onNodeWithText(share).performClick()
            compose.waitUntil(5_000) { reportFile.isFile }
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context, "${BuildConfig.APPLICATION_ID}.updates", reportFile)
            context.contentResolver.openInputStream(uri).use { input ->
                assertNotNull(input)
                val report = JSONObject(input!!.bufferedReader().readText())
                val events = report.getJSONObject("failureRecords").getJSONArray("records")
                val sharedFailure = (0 until events.length()).map(events::getJSONObject)
                    .first { it.getString("operationId") == operationId }
                assertEquals("render", sharedFailure.getString("stage"))
                assertEquals("failed", sharedFailure.getString("outcome"))
                assertEquals("notification_display_failed", sharedFailure.getString("reason"))
                assertFalse(report.toString().contains(sourcePackage))
                assertFalse(report.toString().contains(titleSecret))
                assertFalse(report.toString().contains(textSecret))
                assertFalse(report.toString().contains(notificationKey))
            }
        } finally {
            listener?.let { service ->
                (NotificationService::class.java.getDeclaredField("animationWorker").apply { isAccessible = true }
                    .get(service) as java.util.concurrent.ExecutorService).shutdownNow()
                (NotificationService::class.java.getDeclaredField("notificationDiagnosticsWorker").apply { isAccessible = true }
                    .get(service) as java.util.concurrent.ExecutorService).shutdownNow()
            }
            setField(null, NotificationService::class.java, "instance", null)
            RearDisplay.attach(null)
            RearCastNotification.attach(null)
            RearAnimationManager.endAnimation(RearAnimationManager.getCurrentAnimation())
            val mrssEdit = mrssSettings.edit().clear()
            originalMrss.forEach { (key, value) ->
                when (value) {
                    is Boolean -> mrssEdit.putBoolean(key, value)
                    is Int -> mrssEdit.putInt(key, value)
                    is Long -> mrssEdit.putLong(key, value)
                    is Float -> mrssEdit.putFloat(key, value)
                    is String -> mrssEdit.putString(key, value)
                    is Set<*> -> mrssEdit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            mrssEdit.commit()
            val flutterEdit = flutterSettings.edit()
            if (hadEnabled) flutterEdit.putBoolean(enabledKey, originalEnabled) else flutterEdit.remove(enabledKey)
            flutterEdit.commit()
        }
    }

    private fun openDiagnostics() {
        compose.onNodeWithContentDescription(s("nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(s("diagnostics")))
        compose.onNodeWithText(s("diagnostics")).performClick()
    }

    private fun operationIds(context: Context): Set<String> {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject).map { it.getString("operationId") }.toSet()
    }

    private fun findNewDisplayFailure(context: Context, previousIds: Set<String>): JSONObject? {
        val records = FailureDiagnostics.report(context).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject).firstOrNull {
            it.getString("feature") == "notification" && it.getString("stage") == "render"
                    && it.getString("outcome") == "failed" && it.getString("reason") == "notification_display_failed"
                    && it.getString("operationId") !in previousIds
        }
    }

    private fun setField(target: Any?, owner: Class<*>, name: String, value: Any?) {
        owner.getDeclaredField(name).apply { isAccessible = true; set(target, value) }
    }
}
