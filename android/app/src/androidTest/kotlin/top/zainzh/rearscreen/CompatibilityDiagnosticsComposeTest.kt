package top.zainzh.rearscreen

import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.os.Bundle
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.lang.reflect.Proxy
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class CompatibilityDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun s(key: String) = NativeStrings.get(compose.activity, key)

    @Test fun legacySnapshotKeepsSafeMeasurementsAndDropsPathsIdsAndFreeText() {
        val physicalId = "physical-address-secret"
        val raw = JSONObject()
        .put("schema", 1).put("version", BuildConfig.VERSION_NAME).put("package", BuildConfig.APPLICATION_ID)
            .put("moveRootTaskTransactionError", "not_queried: blocked private API on Android 16+")
            .put("serviceUid", 1000).put("physicalDisplayId", physicalId)
            .put("display", JSONObject().put("selectedId", 7).put("selectedUnique", "local:display-secret")
                .put("reason", "secondary_internal_panel")
                .put("displays", org.json.JSONArray().put(JSONObject().put("id", 7).put("width", 400)
                    .put("name", "Owner Alice")
                    .put("height", 600).put("unique", "local:display-secret").put("name", "Rear Panel"))))
            .put("input", JSONObject().put("devices", org.json.JSONArray().put(JSONObject()
                .put("path", "/dev/input/event-secret").put("name", "serial-secret")
                .put("xmin", 0).put("xmax", 1000).put("eligible", true)))
                .put("selected", "/dev/input/event-secret"))
            .put("inputProxy", JSONObject().put("state", "running").put("id", "session-secret")
                .put("node", "/dev/input/event-secret").put("events", 4))
            .put("launchers", org.json.JSONArray().put("com.xiaomi.subscreencenter/.SubScreenLauncher")
                .put("com.xiaomi.subscreencenter/../../content://secret"))
            .put("events", org.json.JSONArray().put("1234567890000 scene_launch secret=/private/path")
                .put("raw exception secret"))
            .put("inputError", "java.io.IOException: /private/path")

        val exported = CompatibilityDiagnosticsExport.project(raw).toString()
        assertFalse(exported.contains("physical-address-secret"))
        assertFalse(exported.contains("display-secret"))
        assertFalse(exported.contains("/dev/input"))
        assertFalse(exported.contains("serial-secret"))
        assertFalse(exported.contains("session-secret"))
        assertFalse(exported.contains("/private/path"))
        val safe = JSONObject(exported)
        assertEquals(1, safe.getInt("schema"))
        assertEquals("not_queried: blocked private API on Android 16+", safe.getString("moveRootTaskTransactionError"))
        assertEquals(7, safe.getJSONObject("display").getInt("selectedId"))
        assertEquals(400, safe.getJSONObject("display").getJSONArray("displays").getJSONObject(0).getInt("width"))
        assertFalse(safe.getJSONObject("display").getJSONArray("displays").getJSONObject(0).has("name"))
        assertEquals(0, safe.getJSONObject("input").getJSONArray("devices").getJSONObject(0).getInt("xmin"))
        assertFalse(safe.has("serviceUid"))
        assertFalse(safe.getBoolean("serviceUidAvailable"))
        assertFalse(safe.getJSONObject("inputProxy").has("id"))
        assertFalse(safe.getJSONObject("inputProxy").has("node"))
        assertEquals(4, safe.getJSONObject("inputProxy").getInt("events"))
        assertEquals(1, safe.getJSONArray("launchers").length())
        assertEquals("1234567890000 scene_launch", safe.getJSONArray("events").getString(0))
        assertTrue(safe.getJSONArray("knownGaps").length() > 0)
    }

    @Test fun legacySnapshotKeepsOnlySupportedPublicServiceIdentities() {
        for (uid in listOf(0, 2000)) {
            val projected = CompatibilityDiagnosticsExport.project(JSONObject().put("serviceUid", uid))
            assertEquals(uid, projected.getInt("serviceUid"))
            assertFalse(projected.has("serviceUidAvailable"))
        }
        for (uid in listOf(1000, 12345, -1)) {
            val projected = CompatibilityDiagnosticsExport.project(JSONObject().put("serviceUid", uid))
            assertFalse(projected.has("serviceUid"))
            assertFalse(projected.getBoolean("serviceUidAvailable"))
        }
        val nonIntegral = CompatibilityDiagnosticsExport.project(JSONObject().put("serviceUid", 2000.5))
        assertFalse(nonIntegral.has("serviceUid"))
        assertFalse(nonIntegral.getBoolean("serviceUidAvailable"))
        assertFalse(CompatibilityDiagnosticsExport.project(JSONObject()).has("serviceUidAvailable"))
    }

    @Test fun recordsPersistExpireAndProtectKeyWallpaperFailureAtCapacity() { runBlocking {
        val directory = java.io.File(compose.activity.cacheDir, "diagnostic-ledger-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val context = object : ContextWrapper(compose.activity.applicationContext) {
            override fun getNoBackupFilesDir() = directory
        }
        val now = System.currentTimeMillis()
        val operationId = "00000000-0000-0000-0000-000000000002"
        val aggregateId = "00000000-0000-0000-0000-000000000004"
        val priorVersionId = "00000000-0000-0000-0000-000000000006"
        withContext(Dispatchers.IO) {
            FailureDiagnostics.recordWallpaperFormatRejected(context, operationId,
                AiRearWallpaperArchive.UnsupportedFormat())
            FailureDiagnostics.record(context, FailureDiagnostics.Record(aggregateId, now,
                FailureDiagnostics.Feature.WALLPAPER, FailureDiagnostics.Entry.WALLPAPER_STUDIO,
                FailureDiagnostics.Stage.BACKUP, FailureDiagnostics.Outcome.COMPLETED,
                FailureDiagnostics.Reason.UNKNOWN, setOf(FailureDiagnostics.Evidence.BACKUP_CONFIRMED)))
            FailureDiagnostics.record(context, FailureDiagnostics.Record(aggregateId, now + 1,
                FailureDiagnostics.Feature.WALLPAPER, FailureDiagnostics.Entry.WALLPAPER_STUDIO,
                FailureDiagnostics.Stage.READ_BACK, FailureDiagnostics.Outcome.UNCONFIRMED,
                FailureDiagnostics.Reason.TIMEOUT, setOf(FailureDiagnostics.Evidence.WRITE_CONFIRMED)))
            FailureDiagnostics.record(context, FailureDiagnostics.Record(priorVersionId, now,
                FailureDiagnostics.Feature.WALLPAPER, FailureDiagnostics.Entry.WALLPAPER_STUDIO,
                FailureDiagnostics.Stage.START, FailureDiagnostics.Outcome.FAILED,
                FailureDiagnostics.Reason.UNKNOWN, emptySet(), "3.9.0"))
            FailureDiagnostics.aggregate(context, FailureDiagnostics.Feature.NOTIFICATION,
                FailureDiagnostics.Entry.BACKGROUND, FailureDiagnostics.Reason.RESOURCE_BUSY, now)
            FailureDiagnostics.aggregate(context, FailureDiagnostics.Feature.NOTIFICATION,
                FailureDiagnostics.Entry.BACKGROUND, FailureDiagnostics.Reason.RESOURCE_BUSY, now + 1)
            FailureDiagnostics.aggregate(context, FailureDiagnostics.Feature.NOTIFICATION,
                FailureDiagnostics.Entry.BACKGROUND, FailureDiagnostics.Reason.CAPSULE_ROUTED,
                now, 250)
            FailureDiagnostics.record(context, FailureDiagnostics.Record(
                "00000000-0000-0000-0000-000000000005", now - 73L * 60 * 60 * 1000,
                FailureDiagnostics.Feature.WALLPAPER, FailureDiagnostics.Entry.WALLPAPER_STUDIO,
                FailureDiagnostics.Stage.WRITE, FailureDiagnostics.Outcome.FAILED,
                FailureDiagnostics.Reason.UNKNOWN, emptySet()))
            repeat(1_500) {
                FailureDiagnostics.record(context, FailureDiagnostics.Record(
                    java.util.UUID.randomUUID().toString(), now,
                    FailureDiagnostics.Feature.WALLPAPER, FailureDiagnostics.Entry.WALLPAPER_STUDIO,
                    FailureDiagnostics.Stage.WRITE, FailureDiagnostics.Outcome.COMPLETED,
                    FailureDiagnostics.Reason.UNKNOWN,
                    setOf(FailureDiagnostics.Evidence.WRITE_CONFIRMED),
                ))
            }
        }

        val store = java.io.File(directory, "feature-diagnostics.json")
        assertTrue(store.length() <= 256 * 1024)
        val reopenedContext = object : ContextWrapper(compose.activity.applicationContext) {
            override fun getNoBackupFilesDir() = directory
        }
        val report = FailureDiagnostics.report(reopenedContext)
        assertTrue(report.getInt("recordsTrimmed") > 0)
        val records = report.getJSONArray("records")
        val compactEventBytes = records.toString().toByteArray().size +
            report.getJSONArray("aggregates").toString().toByteArray().size
        assertTrue(compactEventBytes <= 256 * 1024)
        assertTrue((0 until records.length()).map(records::getJSONObject)
            .any { it.getString("operationId") == operationId && it.getString("outcome") == "rejected" })
        val aggregate = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == aggregateId }
        assertEquals("read_back", aggregate.getString("stage"))
        assertEquals("unconfirmed", aggregate.getString("outcome"))
        assertEquals(2, aggregate.getJSONArray("evidence").length())
        val priorVersion = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == priorVersionId }
        assertEquals("3.9.0", priorVersion.getString("appVersion"))
        val grouped = report.getJSONArray("aggregates")
        assertEquals(2, grouped.length())
        assertEquals(2, (0 until grouped.length()).map(grouped::getJSONObject)
            .single { it.getString("reason") == "resource_busy" }.getInt("count"))
        assertEquals(250, (0 until grouped.length()).map(grouped::getJSONObject)
            .single { it.getString("reason") == "capsule_routed" }.getInt("count"))
        val expiredReport = FailureDiagnostics.report(reopenedContext, now + 73L * 60 * 60 * 1000)
        assertEquals(0, expiredReport.getJSONArray("records").length())
        assertEquals(0, expiredReport.getJSONArray("aggregates").length())
        assertTrue(expiredReport.getInt("recordsTrimmed") >= 1_502)
        directory.deleteRecursively()
        Unit
    } }

    private fun rejectUnsupportedCarrier(operationId: String) {
        val candidate = File(compose.activity.cacheDir, "format-reject-$operationId.zip")
        ZipOutputStream(candidate.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.xml"))
            zip.write("<Widget/>".toByteArray())
            zip.closeEntry()
        }
        val original = candidate.readBytes()
        val output = ByteArrayOutputStream()
        val component = "example.app/example.app.MainActivity"
        val failure = assertThrows(AiRearWallpaperArchive.UnsupportedFormat::class.java) {
            AiRearWallpaperArchive.write(candidate, output,
                AiRearWallpaperArchive.Viewport(976, 596, 0, 0, 0, 0),
                AiRearGrid().bind(0, component), mapOf(component to AiRearWallpaperArchive.Badge("Demo")),
                AiRearWallpaperArchive.Badge("All"), null,
                AiRearWallpaperArchive.Activation(BuildConfig.APPLICATION_ID,
                    AiRearWallpaperActivationActivity::class.java.name, "0123456789abcdef0123456789abcdef"))
        }
        assertTrue(FailureDiagnostics.recordWallpaperFormatRejected(compose.activity, operationId, failure))
        assertEquals(0, output.size())
        assertArrayEquals(original, candidate.readBytes())
        candidate.delete()
    }
    private fun openReport() {
        DiagnosticsReportUi(compose, compose.activity).openDiagnostics()
    }

    private fun requestShizukuUnavailableEvidence(): JSONObject {
        val switched = java.util.concurrent.CountDownLatch(1)
        val switchError = java.util.concurrent.atomic.AtomicReference<String>()
        TaskServiceManager.switchMode(compose.activity, PrivilegeMode.SHIZUKU) { error ->
            switchError.set(error)
            switched.countDown()
        }
        assertTrue("TaskService backend switch did not finish", switched.await(10, java.util.concurrent.TimeUnit.SECONDS))
        assertNull(switchError.get())

        val startedAt = System.currentTimeMillis()
        TaskServiceManager.requestConnection(compose.activity)
        compose.waitUntil(10_000) {
            val records = FailureDiagnostics.report(compose.activity).getJSONArray("records")
            (0 until records.length()).any { index ->
                val record = records.getJSONObject(index)
                record.optLong("timestampMs") >= startedAt
                    && record.optString("feature") == "privilege"
                    && record.optString("selectedBackend") == "shizuku"
                    && record.optString("outcome") in setOf("failed", "rejected")
            }
        }
        val records = FailureDiagnostics.report(compose.activity).getJSONArray("records")
        return (0 until records.length()).map(records::getJSONObject).first { record ->
            record.optLong("timestampMs") >= startedAt
                && record.optString("feature") == "privilege"
                && record.optString("selectedBackend") == "shizuku"
                && record.optString("outcome") in setOf("failed", "rejected")
        }.also { record ->
            assertTrue(record.getString("reason") in setOf("authorization_required", "backend_unavailable"))
            assertFalse(record.has("actualBackend"))
        }
    }

    @Test fun reportSurvivesRecreationAndCanBeCopiedWithoutShizuku() {
        val operationId = "00000000-0000-0000-0000-000000000003"
        rejectUnsupportedCarrier(operationId)
        openReport()
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.waitForIdle()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            val preview = android.graphics.Bitmap.createScaledBitmap(bitmap, 460,
                bitmap.height * 460 / bitmap.width, true)
            try {
                val buffer = ByteArrayOutputStream()
                check(preview.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, buffer))
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().addResults(Bundle().apply {
                    putString("diagnostics-overview", Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP))
                })
            } finally {
                if (preview !== bitmap) preview.recycle()
                bitmap.recycle()
            }
        }
        compose.onNodeWithText(compose.activity.getString(R.string.compat_copy)).assertIsDisplayed().performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val report = JSONObject(clipboard.primaryClip!!.getItemAt(0).coerceToText(compose.activity).toString())
            assertEquals(BuildConfig.APPLICATION_ID, report.getString("package"))
            assertTrue(report.getInt("sdk") >= 36)
            assertTrue(report.getLong("snapshotTakenAtMs") > 0)
            assertFalse(report.has("capabilities"))
            val gaps = report.getJSONObject("failureRecords").getJSONArray("knownGaps")
            assertTrue((0 until gaps.length()).map(gaps::getString)
                .contains("control_service_snapshot_unavailable"))
            val failureRecords = report.getJSONObject("failureRecords").getJSONArray("records")
            assertTrue((0 until failureRecords.length()).map(failureRecords::getJSONObject)
                .any { it.getString("operationId") == operationId })
            assertTrue(report.has("virtualCasting"))
            assertFalse(report.has("notificationContent"))
        }
    }
    @Test fun reportCanBeSharedAsAReadableJsonFile() {
        // The carrier validation remains a controlled business result; the user-facing report
        // is still obtained only through the existing share UI and FileProvider URI.
        val operationId = "00000000-0000-0000-0000-000000000001"
        rejectUnsupportedCarrier(operationId)
        val privilegeFailure = requestShizukuUnavailableEvidence()
        val privilegeOperation = privilegeFailure.getString("operationId")
        openReport()
        val sharedReport = DiagnosticsReportUi(compose, compose.activity).shareReport()
        assertEquals(BuildConfig.APPLICATION_ID, sharedReport.getString("package"))
        val records = sharedReport.getJSONObject("failureRecords")
        assertEquals(1, records.getInt("schemaVersion"))
        val events = records.getJSONArray("records")
        val failure = (0 until events.length()).map(events::getJSONObject)
            .first { it.getString("operationId") == operationId }
        assertEquals(operationId, failure.getString("operationId"))
        assertEquals("wallpaper", failure.getString("feature"))
        assertEquals("candidate_format_validation", failure.getString("stage"))
        assertEquals("rejected", failure.getString("outcome"))
        assertEquals("unsupported_archive", failure.getString("reason"))
        assertTrue((0 until failure.getJSONArray("evidence").length())
            .map(failure.getJSONArray("evidence")::getString).contains("source_not_written"))
        val privilege = (0 until events.length()).map(events::getJSONObject)
            .first { it.getString("operationId") == privilegeOperation }
        assertEquals("privilege", privilege.getString("feature"))
        assertEquals("shizuku", privilege.getString("selectedBackend"))
        assertEquals(privilegeFailure.getString("reason"), privilege.getString("reason"))
        assertFalse(privilege.has("actualBackend"))
        assertFalse(sharedReport.toString().contains("/storage/emulated/0/Android/data"))
        assertEquals(BuildConfig.VERSION_NAME, sharedReport.getString("version"))
    }

    @Test fun wallpaperPrewriteRejectionReachesTheSharedReportFromTheStudioEntry() {
        val initialActivity = compose.activity
        val preferences = initialActivity.getSharedPreferences(AiRearWallpaperBinding.PREFS, Context.MODE_PRIVATE)
        val originalGridValues = (0..5).associate { "app_$it" to preferences.getString("app_$it", null) }
        val originalAllApps = preferences.getBoolean("all_apps", false)
        val activeFile = File(initialActivity.noBackupFilesDir, "ai-rear-wallpaper/active")
        assertFalse("This isolated editor test requires no existing wallpaper journal", activeFile.exists())
        val startedAt = System.currentTimeMillis()
        assertTrue("Debug Binder receipt must arm once", DebugDiagnosticsBinderFixture.armWallpaperOwnerReceipt())

        try {
            val fixtureEditor = preferences.edit().putBoolean("all_apps", true)
            originalGridValues.keys.forEach(fixtureEditor::remove)
            assertTrue("The fixture draft must be applied before opening the editor", fixtureEditor.commit())
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            val context = compose.activity
            compose.onNodeWithTag("home_list").performScrollToNode(hasTestTag("ai_rear_wallpaper_entry"))
            compose.onNodeWithTag("ai_rear_wallpaper_entry").assertIsDisplayed().performClick()
            compose.onNodeWithTag("ai_rear_editor").assertIsDisplayed()
            compose.onNodeWithTag("ai_rear_pick_work").performClick()
            compose.onNodeWithTag("ai_rear_works").assertIsDisplayed()
            val fixtureId = DebugDiagnosticsBinderFixture.wallpaperFixtureId()
            compose.onNodeWithTag("ai_rear_work_$fixtureId").assertIsDisplayed().performClick()
            compose.onNodeWithTag("ai_rear_editor")
                .performScrollToNode(hasTestTag("ai_rear_primary_action"))
            compose.onNodeWithTag("ai_rear_primary_action").assertIsEnabled()
            compose.onNodeWithTag("ai_rear_primary_action").performClick()
            try {
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(context.getString(R.string.ai_rear_legacy_owner_installed))
                        .fetchSemanticsNodes().isNotEmpty()
                }
            } catch (timeout: AssertionError) {
                val status = compose.onAllNodesWithTag("ai_rear_status").fetchSemanticsNodes()
                    .joinToString { it.config.toString() }.ifEmpty { "<no status node>" }
                val confirmationVisible = compose.onAllNodesWithTag("wallpaper_replace_confirm")
                    .fetchSemanticsNodes().isNotEmpty()
                throw AssertionError(
                    "Expected legacy-owner refusal; status=$status; confirmationVisible=$confirmationVisible",
                    timeout,
                )
            }
            compose.onNodeWithText(context.getString(R.string.ai_rear_legacy_owner_installed))
                .assertIsDisplayed()

            compose.onNodeWithTag("ai_rear_back").performClick()
            val report = DiagnosticsReportUi(compose, context).openAndShareReport()
            val reportText = report.toString()
            val exported = report.getJSONObject("failureRecords").getJSONArray("records")
            val rejected = (0 until exported.length()).map(exported::getJSONObject)
                .filter { it.getLong("timestampMs") >= startedAt &&
                    it.getString("reason") == "wallpaper_legacy_owner_active" }
            assertEquals("The normal editor action must create exactly one rejected row in the shared JSON", 1,
                rejected.size)
            val shared = rejected.single()
            assertEquals("check", shared.getString("stage"))
            assertEquals("rejected", shared.getString("outcome"))
            assertEquals("wallpaper_legacy_owner_active", shared.getString("reason"))
            assertEquals(1, shared.getJSONArray("evidence").length())
            assertEquals("source_not_written", shared.getJSONArray("evidence").getString(0))
            assertFalse(shared.has("wallpaperId"))
            assertFalse(shared.has("title"))
            assertFalse(reportText.contains(DebugDiagnosticsBinderFixture.wallpaperFixtureId()))
            assertFalse(reportText.contains(DebugDiagnosticsBinderFixture.wallpaperFixtureTitle()))
            assertFalse(reportText.contains(DebugDiagnosticsBinderFixture.wallpaperFixtureTicket()))
            assertFalse("The refusal must not create a wallpaper journal active directory", activeFile.exists())
        } finally {
            val editor = preferences.edit().putBoolean("all_apps", originalAllApps)
            originalGridValues.forEach { (key, value) ->
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }
            editor.commit()
            DebugDiagnosticsBinderFixture.finishWallpaperEditorReceipt()
        }
    }

    @Test fun notificationReturnPreservesPartialAndCompletedStatesThroughKeeperTeardown() {
        assertNotificationReturnSharedReport(launcherRestoreConfirmed = false)
        assertNotificationReturnSharedReport(launcherRestoreConfirmed = true)
    }

    private fun assertNotificationReturnSharedReport(launcherRestoreConfirmed: Boolean) {
        compose.waitUntil(10_000) {
            compose.activityRule.scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED
        }
        val context = compose.activity
        val task = context.taskId
        assertTrue("The running host task id must be positive", task > 0)
        assertTrue(DebugDiagnosticsBinderFixture.armKeeperReturn(task, launcherRestoreConfirmed))
        val operationStartedAt = System.currentTimeMillis()
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
            val notifications = context.getSystemService(android.app.NotificationManager::class.java)
            assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
            assertTrue("App notifications must be enabled before waiting for the Keeper", notifications.areNotificationsEnabled())
            context.startForegroundService(android.content.Intent(context, RearScreenKeeperService::class.java)
                .putExtra("diagnosticsKeeperFixture", true)
                .putExtra("lastMovedTask", "${context.packageName}:$task"))

            // Android may defer the default foreground-notification row before exposing it to observers.
            compose.waitUntil(30_000) { notifications.activeNotifications.any { it.id == 10001 } }
            val notification = notifications.activeNotifications.single { it.id == 10001 }.notification
            val returnAction = checkNotNull(notification.contentIntent) {
                "The Keeper's actual return notification must expose its PendingIntent"
            }
            returnAction.send()
            compose.waitUntil(10_000) {
                DebugDiagnosticsBinderFixture.keeperMoveObserved() &&
                    !RearScreenKeeperService.isRunning()
            }
            assertEquals(launcherRestoreConfirmed,
                DebugDiagnosticsBinderFixture.keeperLauncherRestoreObserved())

            val report = DiagnosticsReportUi(compose, context).openAndShareReport()
            val exported = report.getJSONObject("failureRecords").getJSONArray("records")
            val returned = (0 until exported.length()).map(exported::getJSONObject)
                .filter { it.getLong("timestampMs") >= operationStartedAt &&
                    it.getString("feature") == "cast" && it.getString("entry") == "notification_action" }
            assertEquals("The shared JSON must retain exactly one final return record", 1, returned.size)
            val shared = returned.single()
            val expectedOutcome = if (launcherRestoreConfirmed) "completed" else "partial"
            assertEquals("restore", shared.getString("stage"))
            assertEquals(expectedOutcome, shared.getString("outcome"))
            val evidence = (0 until shared.getJSONArray("evidence").length())
                .map(shared.getJSONArray("evidence")::getString)
            assertTrue(evidence.contains("task_return_confirmed"))
            assertEquals(launcherRestoreConfirmed, evidence.contains("launcher_restore_confirmed"))
        } finally {
            if (RearScreenKeeperService.isRunning())
                context.stopService(android.content.Intent(context, RearScreenKeeperService::class.java))
            DebugDiagnosticsBinderFixture.finishKeeperReceipt()
        }
    }

    @Test fun screenshotFallbackIsSharedThroughTheExistingFileProviderWithoutMediaDetails() {
        val context = compose.activity
        val ledger = File(context.noBackupFilesDir, "feature-diagnostics.json")
        val priorLedger = ledger.takeIf { it.isFile }?.readBytes()
        val source = File.createTempFile("screenshot-business-result-", ".png", context.cacheDir)
        val image = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.RED)
            setPixel(1, 0, Color.GREEN)
            setPixel(2, 0, Color.BLUE)
            setPixel(3, 0, Color.YELLOW)
            setPixel(0, 1, Color.CYAN)
            setPixel(1, 1, Color.MAGENTA)
            setPixel(2, 1, Color.WHITE)
            setPixel(3, 1, Color.BLACK)
        }
        source.outputStream().use { output ->
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        image.recycle()
        val mediaBefore = screenshotUris(context)
        val priorScreenshotIds = (0 until FailureDiagnostics.report(context).getJSONArray("records").length())
            .map { FailureDiagnostics.report(context).getJSONArray("records").getJSONObject(it).getString("operationId") }
            .toSet()

        try {
            val service = Proxy.newProxyInstance(ITaskService::class.java.classLoader,
                arrayOf(ITaskService::class.java)) { _, method, args ->
                if (method.name == "captureRearScreenshot") {
                    val metadata = args!![0] as IntArray
                    metadata[0] = 0
                    metadata[1] = 4
                    metadata[2] = 2
                    ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
                } else throw UnsupportedOperationException(method.name)
            } as ITaskService
            val result = RearScreenshotPipeline.capture(context, service,
                RearScreenshotPreferences.Options(true, false, "full", "BK"), FailureDiagnostics.Entry.URI,
                RearScreenshotPipeline.Progress { },
                RearScreenshotPipeline.ShellLoader { _, _ -> throw IOException("fixture shell unavailable") })
            assertEquals(RearScreenshotPipeline.Result.ORIGINAL_FALLBACK, result)

            val report = FailureDiagnostics.report(context).getJSONArray("records")
            val failure = (0 until report.length()).map(report::getJSONObject)
                .single { it.getString("feature") == "screenshot" && it.getString("operationId") !in priorScreenshotIds }
            assertEquals("uri", failure.getString("entry"))
            assertEquals("shell_prepare", failure.getString("stage"))
            assertEquals("partial", failure.getString("outcome"))
            assertEquals("shell_failed", failure.getString("reason"))
            assertTrue(failure.getJSONArray("evidence").toString().contains("original_saved"))
            assertFalse(failure.has("image"))
            assertFalse(failure.has("fileName"))
            assertFalse(failure.has("uri"))
            assertFalse(failure.has("path"))

            openReport()
            val exported = File(context.cacheDir, "diagnostics/Yingqiao-compatibility.json")
            exported.delete()
            compose.onNodeWithText(context.getString(R.string.compat_share)).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { exported.isFile }
            val shared = JSONObject(exported.readText())
            val sharedRecords = shared.getJSONObject("failureRecords").getJSONArray("records")
            val sharedFailure = (0 until sharedRecords.length()).map(sharedRecords::getJSONObject)
                .single { it.getString("operationId") == failure.getString("operationId") }
            assertEquals("partial", sharedFailure.getString("outcome"))
            assertEquals("shell_failed", sharedFailure.getString("reason"))
            val sharedText = exported.readText()
            assertFalse(sharedText.contains("screenshot-business-result-"))
            assertFalse(sharedText.contains("Pictures/RearDisplay"))
            val providerUri = androidx.core.content.FileProvider.getUriForFile(context,
                "${BuildConfig.APPLICATION_ID}.updates", exported)
            context.contentResolver.openInputStream(providerUri).use { input ->
                assertNotNull(input)
                val throughProvider = JSONObject(input!!.bufferedReader().readText())
                assertEquals("partial", (0 until throughProvider.getJSONObject("failureRecords")
                    .getJSONArray("records").length()).map {
                    throughProvider.getJSONObject("failureRecords").getJSONArray("records").getJSONObject(it)
                }.single { it.getString("operationId") == failure.getString("operationId") }.getString("outcome"))
            }
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("input keyevent KEYCODE_BACK").close()
        } finally {
            source.delete()
            screenshotUris(context).minus(mediaBefore).forEach { context.contentResolver.delete(it, null, null) }
            if (priorLedger == null) ledger.delete() else ledger.writeBytes(priorLedger)
        }
    }

    private fun screenshotUris(context: Context): Set<Uri> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "owner_package_name=? AND relative_path=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(context.packageName, "Pictures/RearDisplay/"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val result = mutableSetOf<Uri>()
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf("_id"), query, null)?.use { cursor ->
            while (cursor.moveToNext()) result += android.content.ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
        }
        return result
    }
}
