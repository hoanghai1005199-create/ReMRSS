package top.zainzh.rearscreen

import android.graphics.Bitmap
import android.content.ContextWrapper
import android.os.Bundle
import android.util.Base64
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.WindowSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import top.zainzh.rearscreen.lab.LabAppMetadata
import top.zainzh.rearscreen.lab.LabBundleDraft
import top.zainzh.rearscreen.lab.LabBundleEntry
import top.zainzh.rearscreen.lab.LabBundlePackager
import top.zainzh.rearscreen.lab.LabDeviceMetadata
import top.zainzh.rearscreen.lab.LabSessionCaptureCard
import top.zainzh.rearscreen.lab.LabSessionCaptureEngine
import top.zainzh.rearscreen.lab.LabSessionCaptureSource
import top.zainzh.rearscreen.lab.LabSessionCaptureState
import top.zainzh.rearscreen.lab.LabSessionTimer
import top.zainzh.rearscreen.lab.LabStoredBundle
import top.zainzh.rearscreen.lab.LabTimeWindow
import top.zainzh.rearscreen.lab.LabWorkbenchActions
import top.zainzh.rearscreen.lab.LabWorkbenchScreen
import top.zainzh.rearscreen.lab.LabWorkbenchStrings
import top.zainzh.rearscreen.lab.LabWorkbenchUiState
import top.zainzh.rearscreen.lab.attachLabScreenshot
import top.zainzh.rearscreen.lab.buildLabWindowedDiagnosticsSlice
import top.zainzh.rearscreen.lab.recordLabScreenshotFailure

@RunWith(AndroidJUnit4::class)
class LabSessionCaptureComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComposeTestHostActivity>()

    private fun screenshotPng(): ByteArray {
        val bitmap = Bitmap.createBitmap(976, 596, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(25, 62, 96))
        return try {
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun captureCardTransitionsFromIdleToRecordingWithCountdownScreenshotAndStopAction() {
        var stopped = false
        var attached = 0

        compose.setContent {
            var captureState by remember { mutableStateOf<LabSessionCaptureState>(LabSessionCaptureState.IDLE) }
            AppTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1.5f)) {
                    LabSessionCaptureCard(
                        sessionState = captureState,
                        onStartCapture = {
                            captureState = LabSessionCaptureState.RECORDING(
                                startedAtMs = 1_000L,
                                elapsedMs = 45_000L,
                                remainingMs = 135_000L,
                                attachedScreenshotsCount = 0,
                            )
                        },
                        onAttachScreenshot = {
                            attached++
                            val current = captureState as? LabSessionCaptureState.RECORDING ?: return@LabSessionCaptureCard
                            captureState = current.copy(attachedScreenshotsCount = current.attachedScreenshotsCount + 1)
                        },
                        onStopCapture = {
                            stopped = true
                            captureState = LabSessionCaptureState.IDLE
                        },
                    )
                }
            }
        }

        compose.onNodeWithTag("lab_session_start_button").assertIsDisplayed().performClick()
        compose.onNodeWithTag("lab_session_elapsed_text").assertIsDisplayed()
        compose.onNodeWithText("0:45 / 3:00").assertIsDisplayed()
        compose.onNodeWithTag("lab_session_progress").assertIsDisplayed()
        compose.onNodeWithTag("lab_session_attach_screenshot_button").assertIsDisplayed().performClick()
        assertTrue(attached == 1)
        compose.onNodeWithTag("lab_session_stop_button").assertIsDisplayed().performClick()
        assertTrue(stopped)
    }

    @Test
    fun stoppedSessionPreviewKeepsOptionalScreenshotUncheckedByDefault() {
        var switchToLightLandscape: (() -> Unit)? = null
        val packager = LabBundlePackager()
        val draft = LabBundleDraft(
            captureMode = "SESSION_CAPTURE",
            timeWindow = LabTimeWindow.from(1_700_000_000_000L, 1_700_000_030_000L),
            app = LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.1-compat", 40001L, "compatibility", "mrss-compat"),
            device = LabDeviceMetadata(
                manufacturer = "Xiaomi",
                brand = "Xiaomi",
                model = "25102RKBEC",
                device = "pandora",
                marketName = "Xiaomi 17 Pro",
                sdkInt = 36,
                release = "16",
                miuiVersion = "OS3.0.1",
                buildDisplay = "BP1A",
                fingerprintHash = "b".repeat(64),
            ),
            entries = listOf(
                LabBundleEntry("snapshots/before_state.json", "{}".toByteArray(), "snapshot"),
                LabBundleEntry("snapshots/after_state.json", "{}".toByteArray(), "snapshot"),
                LabBundleEntry("diagnostics/failure_diagnostics.json", "{\"records\":[]}".toByteArray(), "diagnostics"),
                LabBundleEntry("logs/session_logcat.txt", "I/DisplayManager: timestampMs=1700000030000".toByteArray(), "log"),
                LabBundleEntry(
                    path = "attachments/incident_shot.png",
                    content = screenshotPng(),
                    category = "attachment",
                    optional = true,
                    selected = false,
                    textPreview = null,
                ),
            ),
            correlatedOperationIds = listOf("op-session-01"),
            sizeLimitBytes = 5L * 1024L * 1024L,
        )
        val preview = packager.preview(draft)

        compose.setContent {
            var configuration by remember { mutableIntStateOf(0) }
            switchToLightLandscape = { configuration = 1 }
            var state by remember {
                mutableStateOf(
                    LabWorkbenchUiState(
                        draft = draft,
                        preview = preview,
                        selectedPaths = preview.entries.filter { it.selected }.map { it.path }.toSet(),
                    ),
                )
            }
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.DarkMode(isDarkMode = configuration == 0),
            ) {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.FontScale(if (configuration == 0) 1f else 1.5f),
                ) {
                    DeviceConfigurationOverride(
                        DeviceConfigurationOverride.WindowSize(
                            if (configuration == 0) DpSize(400.dp, 800.dp) else DpSize(800.dp, 400.dp),
                        ),
                    ) {
                        key(configuration) {
                            AppTheme {
                                LabWorkbenchScreen(
                                    state = state,
                                    dark = configuration == 0,
                                    strings = LabWorkbenchStrings(
                                        pageTitle = "映桥 联调版",
                                        disclaimerTitle = "仅用于定向兼容联调",
                                        disclaimerBody = "本地打包，不自动上传。",
                                        probeAction = "开始机型测绘",
                                        probeRunning = "正在采集…",
                                        previewTitle = "检查采样包",
                                        previewPrivacy = "分享前请检查内容。",
                                        shareAction = "系统分享",
                                        saveDownloadsAction = "另存到下载目录",
                                        downloadPathTemplate = "已保存到 Download/ReMRSS-Lab/%1\$s",
                                        copyFilenameAction = "复制文件名",
                                        recentTitle = "最近的采样包",
                                        reshareAction = "重新分享",
                                        deleteAction = "删除采样包",
                                        optionalAttachmentLabel = "可选附件（默认不选）",
                                        knownGapsTitle = "未能获取的信息",
                                        openIssueAction = "复制摘要并打开 GitHub",
                                        cancelAction = "取消",
                                    ),
                                    onBack = {},
                                    actions = object : LabWorkbenchActions {
                                        override fun runDeviceProbe() {}
                                        override fun toggleOptionalFile(path: String) {
                                            val next = state.selectedPaths.toMutableSet()
                                            if (!next.add(path)) next.remove(path)
                                            state = state.copy(selectedPaths = next)
                                        }
                                        override fun toggleFilePreview(path: String) {
                                            val next = state.expandedPaths.toMutableSet()
                                            if (!next.add(path)) next.remove(path)
                                            state = state.copy(expandedPaths = next)
                                        }
                                        override fun closePreview() {}
                                        override fun shareCurrentPreview() {}
                                        override fun saveCurrentPreviewToDownloads() {}
                                        override fun openGitHubIssueHelper() {}
                                        override fun copyFileName(fileName: String) {}
                                        override fun dismissDownloadReceipt() {}
                                        override fun reshareStoredBundle(bundle: LabStoredBundle) {}
                                        override fun saveStoredBundleToDownloads(bundle: LabStoredBundle) {}
                                        override fun requestDeleteBundle(bundle: LabStoredBundle) {}
                                        override fun confirmDeleteBundle() {}
                                        override fun cancelDeleteBundle() {}
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(hasTestTag("lab_optional_checkbox_attachments/incident_shot.png"))
        compose.onNodeWithTag("lab_preview_file_attachments/incident_shot.png").performClick()
        compose.onNodeWithTag("lab_preview_image_attachments/incident_shot.png")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(200.dp)
            .assertHeightIsAtLeast(100.dp)
        compose.onNodeWithTag("lab_optional_checkbox_attachments/incident_shot.png").assertIsOff()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = compose.onNodeWithTag("lab_preview_list").captureToImage()
        val thumbnail = image.asAndroidBitmap()
        try {
            val output = ByteArrayOutputStream()
            check(thumbnail.compress(Bitmap.CompressFormat.JPEG, 88, output))
            instrumentation.addResults(Bundle().apply {
                putString("lab_optional_screenshot_preview_thumbnail", Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
            })
        } finally {
            thumbnail.recycle()
        }
        checkNotNull(switchToLightLandscape).invoke()
        compose.waitForIdle()
        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(hasTestTag("lab_preview_image_attachments/incident_shot.png"))
        compose.onNodeWithTag("lab_preview_image_attachments/incident_shot.png")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(200.dp)
            .assertHeightIsAtLeast(100.dp)
        val lightLandscapeBitmap = compose.onNodeWithTag("lab_preview_list").captureToImage().asAndroidBitmap()
        try {
            val output = ByteArrayOutputStream()
            check(lightLandscapeBitmap.compress(Bitmap.CompressFormat.JPEG, 88, output))
            instrumentation.addResults(Bundle().apply {
                putString("lab_optional_screenshot_preview_light_landscape", Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
            })
        } finally {
            lightLandscapeBitmap.recycle()
        }
        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(hasTestTag("lab_optional_checkbox_attachments/incident_shot.png"))
        compose.onNodeWithTag("lab_optional_checkbox_attachments/incident_shot.png").assertIsOff()
        compose.onNodeWithTag("lab_optional_checkbox_attachments/incident_shot.png")
            .performClick()
            .assertIsOn()
    }

    @Test
    fun screenshotAttachUsesProductionDecodeGateAndExportsOneOptionalPng() {
        var now = System.currentTimeMillis()
        val operationIds = mutableListOf<String>()
        val diagnosticsDirectory = java.nio.file.Files.createTempDirectory(
            compose.activity.cacheDir.toPath(), "lab-failure-ledger-"
        ).toFile()
        val diagnosticsContext = object : ContextWrapper(compose.activity) {
            override fun getNoBackupFilesDir() = diagnosticsDirectory
        }
        val engine = LabSessionCaptureEngine(
            source = object : LabSessionCaptureSource {
                override fun captureStateSnapshot() = "{}"
                override fun readLogcat(startedAtMs: Long, endedAtMs: Long) = ""
            },
            clock = { now },
            timer = LabSessionTimer { _, _ -> LabSessionTimer.Cancellation {} },
            metadataProvider = top.zainzh.rearscreen.lab.LabProbeMetadataProvider {
                top.zainzh.rearscreen.lab.LabProbeMetadata(
                    LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.1-compat", 40001L, "compatibility", "mrss-compat"),
                    LabDeviceMetadata("Xiaomi", "Xiaomi", "25102RKBEC", "pandora", "Xiaomi 17 Pro", 36, "16", "OS3.0.1", "BP1A", "b".repeat(64)),
                )
            },
            diagnosticsProvider = { start, end ->
                buildLabWindowedDiagnosticsSlice(diagnosticsContext, start, end)
            },
        )
        engine.start()
        val invalidPng = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
        runCatching {
            attachLabScreenshot(engine, now, invalidPng) {
                operationIds += recordLabScreenshotFailure(diagnosticsContext, now)
            }
        }
            .onSuccess { error("Undecodable PNG should not be attached") }
        assertTrue("Capture failure should be recorded once", operationIds.size == 1)
        val attached = attachLabScreenshot(engine, now + 1, screenshotPng()) {
            operationIds += recordLabScreenshotFailure(diagnosticsContext, now + 1)
        }
        assertTrue(attached is LabSessionCaptureState.RECORDING)
        now += 1_000
        val completed = engine.stop("USER_STOP") as LabSessionCaptureState.COMPLETED
        val screenshotPath = "attachments/rear_shot_${now - 999}.png"
        assertTrue(completed.draft.entries.any { it.path == screenshotPath })
        assertFalse(completed.draft.entries.any { it.path.contains(".png.png") })
        assertEquals(listOf(operationIds.single()), completed.draft.correlatedOperationIds)

        val output = java.io.File.createTempFile("lab-screenshot-attach-", ".zip", compose.activity.cacheDir)
        try {
            val required = completed.draft.entries.filterNot { it.optional }.map { it.path }.toSet()
            LabBundlePackager().writeZip(completed.draft, required, output)
            java.util.zip.ZipFile(output).use { zip ->
                assertTrue(zip.getEntry(screenshotPath) == null)
                val diagnostics = zip.getInputStream(zip.getEntry("diagnostics/failure_diagnostics.json"))
                    .bufferedReader().readText()
                val records = org.json.JSONObject(diagnostics).getJSONArray("records")
                assertEquals(1, records.length())
                val record = records.getJSONObject(0)
                assertEquals(operationIds.single(), record.getString("operationId"))
                assertEquals("screenshot", record.getString("feature"))
                assertEquals("capture", record.getString("stage"))
                assertEquals("failed", record.getString("outcome"))
                assertEquals("capture_failed", record.getString("reason"))
            }
            LabBundlePackager().writeZip(completed.draft, required + screenshotPath, output)
            java.util.zip.ZipFile(output).use { assertTrue(it.getEntry(screenshotPath) != null) }
        } finally {
            output.delete()
            diagnosticsDirectory.deleteRecursively()
        }
    }
}
