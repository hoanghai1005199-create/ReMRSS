package top.zainzh.rearscreen

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.zainzh.rearscreen.lab.LabAppMetadata
import top.zainzh.rearscreen.lab.LabBundleDraft
import top.zainzh.rearscreen.lab.LabBundleEntry
import top.zainzh.rearscreen.lab.LabBundlePackager
import top.zainzh.rearscreen.lab.LabDeviceMetadata
import top.zainzh.rearscreen.lab.LabSessionCaptureCard
import top.zainzh.rearscreen.lab.LabSessionCaptureState
import top.zainzh.rearscreen.lab.LabStoredBundle
import top.zainzh.rearscreen.lab.LabTimeWindow
import top.zainzh.rearscreen.lab.LabWorkbenchActions
import top.zainzh.rearscreen.lab.LabWorkbenchScreen
import top.zainzh.rearscreen.lab.LabWorkbenchStrings
import top.zainzh.rearscreen.lab.LabWorkbenchUiState

@RunWith(AndroidJUnit4::class)
class LabSessionCaptureComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComposeTestHostActivity>()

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
                LabBundleEntry("logs/session_logcat.txt", "DisplayManager: ready".toByteArray(), "log"),
                LabBundleEntry(
                    path = "attachments/incident_shot.png",
                    content = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00),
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
            var state by remember {
                mutableStateOf(
                    LabWorkbenchUiState(
                        draft = draft,
                        preview = preview,
                        selectedPaths = preview.entries.filter { it.selected }.map { it.path }.toSet(),
                    ),
                )
            }
            AppTheme {
                LabWorkbenchScreen(
                    state = state,
                    dark = true,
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
                        override fun toggleFilePreview(path: String) {}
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

        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(hasTestTag("lab_optional_checkbox_attachments/incident_shot.png"))
        compose.onNodeWithTag("lab_optional_checkbox_attachments/incident_shot.png")
            .assertIsOff()
            .performClick()
            .assertIsOn()
    }
}
