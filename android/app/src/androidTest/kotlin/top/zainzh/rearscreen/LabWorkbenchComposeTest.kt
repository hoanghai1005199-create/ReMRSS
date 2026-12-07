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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.zainzh.rearscreen.lab.LabAppMetadata
import top.zainzh.rearscreen.lab.LabBundleDraft
import top.zainzh.rearscreen.lab.LabBundleEntry
import top.zainzh.rearscreen.lab.LabBundlePackager
import top.zainzh.rearscreen.lab.LabDeviceMetadata
import top.zainzh.rearscreen.lab.LabDownloadResult
import top.zainzh.rearscreen.lab.LabKnownGap
import top.zainzh.rearscreen.lab.LabStoredBundle
import top.zainzh.rearscreen.lab.LabTimeWindow
import top.zainzh.rearscreen.lab.LabWorkbenchActions
import top.zainzh.rearscreen.lab.LabWorkbenchScreen
import top.zainzh.rearscreen.lab.LabWorkbenchStrings
import top.zainzh.rearscreen.lab.LabWorkbenchUiState
import java.io.File

@RunWith(AndroidJUnit4::class)
class LabWorkbenchComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComposeTestHostActivity>()

    private fun sampleStrings() = LabWorkbenchStrings(
        pageTitle = "映桥 联调版",
        disclaimerTitle = "仅用于定向兼容联调",
        disclaimerBody = "本地打包，不自动上传。",
        probeAction = "开始机型测绘",
        probeRunning = "正在采集兼容性信息…",
        previewTitle = "检查采样包",
        previewPrivacy = "分享前请检查每个文件和脱敏文本。数据不会自动上传。",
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
    )

    private fun sampleDraft(): LabBundleDraft = LabBundleDraft(
        captureMode = "DEVICE_PROBE",
        timeWindow = LabTimeWindow.from(1_700_000_000_000L, 1_700_000_003_000L),
        app = LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.1-compat", 40001L, "compatibility", "mrss-compat"),
        device = LabDeviceMetadata(
            manufacturer = "Xiaomi",
            brand = "Xiaomi",
            model = "25102RKBEC-Long-Market-Variant-Name",
            device = "pandora",
            marketName = "Xiaomi 17 Pro Max Ultra Edition",
            sdkInt = 36,
            release = "16",
            miuiVersion = "OS3.0.1",
            buildDisplay = "BP1A.250101",
            fingerprintHash = "a".repeat(64),
        ),
        entries = listOf(
            LabBundleEntry(
                path = "snapshots/dumpsys_display.txt",
                content = "Display 1: Rear Panel 480x800".toByteArray(),
                category = "snapshot",
                optional = false,
                selected = true,
            ),
            LabBundleEntry(
                path = "attachments/rear_preview_optional.png",
                content = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00),
                category = "attachment",
                optional = true,
                selected = false,
                textPreview = null,
            ),
        ),
        knownGaps = listOf(
            LabKnownGap("input_devices_getevent", "privilege_disconnected", "Shizuku 未连接"),
        ),
    )

    @Test
    fun previewShowsInventoryOptionalUncheckedByDefaultAndDeliveryActions() {
        val packager = LabBundlePackager()
        val draft = sampleDraft()
        val preview = packager.preview(draft)
        var shareCount = 0
        var saveCount = 0
        var issueCount = 0
        var copiedName: String? = null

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
                CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1.4f)) {
                    LabWorkbenchScreen(
                        state = state,
                        strings = sampleStrings(),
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
                            override fun shareCurrentPreview() { shareCount++ }
                            override fun saveCurrentPreviewToDownloads() {
                                saveCount++
                                state = state.copy(
                                    lastDownloadResult = LabDownloadResult(
                                        "remrss-lab-probe-20261207.zip",
                                        "Download/ReMRSS-Lab/remrss-lab-probe-20261207.zip",
                                    ),
                                )
                            }
                            override fun openGitHubIssueHelper() { issueCount++ }
                            override fun copyFileName(fileName: String) { copiedName = fileName }
                            override fun dismissDownloadReceipt() { state = state.copy(lastDownloadResult = null) }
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

        // Known gaps and file inventory are displayed.
        compose.onNodeWithTag("lab_known_gaps_card").assertIsDisplayed()
        compose.onNodeWithTag("lab_preview_file_snapshots/dumpsys_display.txt").performClick()
        compose.onNodeWithTag("lab_preview_content_snapshots/dumpsys_display.txt").assertIsDisplayed()

        // Optional screenshot is unchecked by default and can be toggled on.
        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("lab_optional_checkbox_attachments/rear_preview_optional.png"))
        compose.onNodeWithTag("lab_optional_checkbox_attachments/rear_preview_optional.png")
            .assertIsOff()
            .performClick()
            .assertIsOn()

        // Delivery actions: share, save to Downloads + readable path receipt + copy filename, GitHub summary.
        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("lab_delivery_actions_card"))
        compose.onNodeWithTag("lab_export_share_button").performClick()
        compose.onNodeWithTag("lab_export_save_downloads_button").performClick()
        compose.onNodeWithTag("lab_export_github_issue_button").performClick()

        assertEquals(1, shareCount)
        assertEquals(1, saveCount)
        assertEquals(1, issueCount)

        compose.onNodeWithTag("lab_preview_list")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("lab_download_receipt_card"))
        compose.onNodeWithTag("lab_download_receipt_path").assertIsDisplayed()
        compose.onNodeWithTag("lab_copy_filename_button").performClick()
        assertEquals("remrss-lab-probe-20261207.zip", copiedName)
    }

    @Test
    fun recentBundlesListHandlesEmptyAndDeleteConfirmationInDarkMode() {
        val longName = "remrss-lab-device_probe-Xiaomi-17-Pro-Max-Ultra-20261207-135500.zip"
        val stored = LabStoredBundle(
            file = File("/tmp/$longName"),
            fileName = longName,
            createdAtMillis = 1_700_000_000_000L,
            sizeBytes = 128_400L,
            captureMode = "DEVICE_PROBE",
            deviceModel = "Xiaomi 17 Pro Max",
        )
        var reshared = false
        var deleted = false

        compose.setContent {
            var state by remember { mutableStateOf(LabWorkbenchUiState(recentBundles = listOf(stored))) }
            AppTheme {
                LabWorkbenchScreen(
                    state = state,
                    strings = sampleStrings(),
                    dark = true,
                    onBack = {},
                    actions = object : LabWorkbenchActions {
                        override fun runDeviceProbe() {}
                        override fun toggleOptionalFile(path: String) {}
                        override fun toggleFilePreview(path: String) {}
                        override fun closePreview() {}
                        override fun shareCurrentPreview() {}
                        override fun saveCurrentPreviewToDownloads() {}
                        override fun openGitHubIssueHelper() {}
                        override fun copyFileName(fileName: String) {}
                        override fun dismissDownloadReceipt() {}
                        override fun reshareStoredBundle(bundle: LabStoredBundle) { reshared = true }
                        override fun saveStoredBundleToDownloads(bundle: LabStoredBundle) {}
                        override fun requestDeleteBundle(bundle: LabStoredBundle) {
                            state = state.copy(pendingDeleteBundle = bundle)
                        }
                        override fun confirmDeleteBundle() {
                            deleted = true
                            state = state.copy(pendingDeleteBundle = null, recentBundles = emptyList())
                        }
                        override fun cancelDeleteBundle() { state = state.copy(pendingDeleteBundle = null) }
                    },
                )
            }
        }

        compose.onNodeWithTag("lab_workbench_list")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("lab_recent_reshare_$longName"))
        compose.onNodeWithTag("lab_recent_reshare_$longName").performClick()
        assertTrue(reshared)

        compose.onNodeWithTag("lab_recent_delete_$longName").performClick()
        compose.onNodeWithTag("lab_delete_confirm_button").assertIsDisplayed().performClick()
        assertTrue(deleted)
        compose.onNodeWithTag("lab_recent_empty_card").assertIsDisplayed()
    }
}
