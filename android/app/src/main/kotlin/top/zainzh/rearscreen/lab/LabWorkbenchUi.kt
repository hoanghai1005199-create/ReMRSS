package top.zainzh.rearscreen.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.window.WindowDialog
import top.zainzh.rearscreen.AppActionPair
import top.zainzh.rearscreen.AppCard
import top.zainzh.rearscreen.AppDialogDecisionContent
import top.zainzh.rearscreen.AppDivider
import top.zainzh.rearscreen.AppPageContent
import top.zainzh.rearscreen.AppPalette
import top.zainzh.rearscreen.AppRow
import top.zainzh.rearscreen.AppSection
import top.zainzh.rearscreen.AppSettingsReveal
import top.zainzh.rearscreen.FailureDiagnostics
import top.zainzh.rearscreen.TaskServiceManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

internal data class LabWorkbenchUiState(
    val privilegedConnected: Boolean = false,
    val probing: Boolean = false,
    val draft: LabBundleDraft? = null,
    val preview: LabBundlePreview? = null,
    val selectedPaths: Set<String> = emptySet(),
    val expandedPaths: Set<String> = emptySet(),
    val recentBundles: List<LabStoredBundle> = emptyList(),
    val lastDownloadResult: LabDownloadResult? = null,
    val statusNotice: String? = null,
    val errorNotice: String? = null,
    val pendingDeleteBundle: LabStoredBundle? = null,
    val isolationSnapshot: LabReleaseIsolationSnapshot? = null,
    val showIsolationConfirmDialog: Boolean = false,
    val showPostExportRestoreDialog: Boolean = false,
    val sessionCaptureState: LabSessionCaptureState = LabSessionCaptureState.IDLE,
    val overrides: LabCompatibilityOverrides = LabCompatibilityOverrides(),
    val activeOverridesCount: Int = 0,
    val showingOverridesPanel: Boolean = false,
    val discoveredDisplayCandidates: List<Int> = emptyList(),
    val discoveredTouchCandidates: List<String> = emptyList(),
)

internal data class LabWorkbenchStrings(
    val pageTitle: String,
    val disclaimerTitle: String,
    val disclaimerBody: String,
    val probeAction: String,
    val probeRunning: String,
    val previewTitle: String,
    val previewPrivacy: String,
    val shareAction: String,
    val saveDownloadsAction: String,
    val downloadPathTemplate: String,
    val copyFilenameAction: String,
    val recentTitle: String,
    val reshareAction: String,
    val deleteAction: String,
    val optionalAttachmentLabel: String,
    val knownGapsTitle: String,
    val openIssueAction: String,
    val cancelAction: String,
    val imagePreviewUnavailable: String = "无法预览这张图片。分享前请在原设备确认截图内容。",
) {
    companion object {
        private fun resString(context: Context, key: String, fallback: String): String {
            val id = context.resources.getIdentifier(key, "string", context.packageName)
            return if (id != 0) context.getString(id) else fallback
        }

        fun fromContext(context: Context): LabWorkbenchStrings = LabWorkbenchStrings(
            pageTitle = resString(context, "app_name_compatibility", "映桥 联调版"),
            disclaimerTitle = resString(context, "lab_disclaimer_title", "仅用于定向兼容联调"),
            disclaimerBody = resString(context, "lab_disclaimer_body", "本地打包，不会自动上传，请勿作日常正式版使用。"),
            probeAction = resString(context, "lab_probe_action", "开始机型测绘"),
            probeRunning = resString(context, "lab_probe_running", "正在采集兼容性信息…"),
            previewTitle = resString(context, "lab_probe_preview_title", "检查采样包"),
            previewPrivacy = resString(context, "lab_probe_preview_privacy", "分享前请检查每个文件和脱敏文本。数据不会自动上传。"),
            shareAction = resString(context, "lab_bundle_share", "系统分享"),
            saveDownloadsAction = resString(context, "lab_bundle_save_downloads", "另存到下载目录"),
            downloadPathTemplate = resString(context, "lab_bundle_download_path", "已保存到 Download/ReMRSS-Lab/%1\$s"),
            copyFilenameAction = resString(context, "lab_bundle_copy_filename", "复制文件名"),
            recentTitle = resString(context, "lab_bundle_recent_title", "最近的采样包"),
            reshareAction = resString(context, "lab_bundle_reshare", "重新分享"),
            deleteAction = resString(context, "lab_bundle_delete", "删除采样包"),
            optionalAttachmentLabel = resString(context, "lab_bundle_optional_attachment", "可选附件（默认不选）"),
            knownGapsTitle = resString(context, "lab_bundle_known_gaps", "未能获取的信息"),
            openIssueAction = resString(context, "lab_bundle_open_issue", "复制摘要并打开 GitHub"),
            cancelAction = resString(context, "cancel", "取消"),
            imagePreviewUnavailable = resString(context, "lab_bundle_image_preview_unavailable", "无法预览这张图片。分享前请在原设备确认截图内容。"),
        )
    }
}

internal interface LabWorkbenchActions {
    fun runDeviceProbe()
    fun toggleOptionalFile(path: String)
    fun toggleFilePreview(path: String)
    fun closePreview()
    fun shareCurrentPreview()
    fun saveCurrentPreviewToDownloads()
    fun openGitHubIssueHelper()
    fun copyFileName(fileName: String)
    fun dismissDownloadReceipt()
    fun reshareStoredBundle(bundle: LabStoredBundle)
    fun saveStoredBundleToDownloads(bundle: LabStoredBundle)
    fun requestDeleteBundle(bundle: LabStoredBundle)
    fun confirmDeleteBundle()
    fun cancelDeleteBundle()
    fun requestEnableIsolation() {}
    fun confirmEnableIsolation() {}
    fun dismissIsolationConfirm() {}
    fun restoreFormalRelease() {}
    fun dismissPostExportRestore() {}
    fun startSessionCapture() {}
    fun stopSessionCapture() {}
    fun attachSessionScreenshot() {}
    fun openOverridesPanel() {}
    fun closeOverridesPanel() {}
    fun updateOverrides(overrides: LabCompatibilityOverrides) {}
    fun resetAllOverrides() {}
}

/**
 * Stateful host for the `.compat` lab workbench inside MainActivity.
 * Stripped completely from `release` by R8 via `BuildConfig.LAB_DIAGNOSTICS`.
 */
internal class LabWorkbenchHost(
    private val activity: ComponentActivity,
    savedState: Bundle?,
    private val bridge: LabPrivilegedBridge = TaskServiceLabBridge(),
    private val repository: LabBundleRepository = LabBundleRepository(File(activity.filesDir, "lab_bundles")),
    private val delivery: LabBundleDelivery = LabBundleDelivery(
        AndroidLabShareDispatcher(activity),
        AndroidDownloadsSink(activity),
    ),
    private val packager: LabBundlePackager = LabBundlePackager(),
    private val isolationController: LabReleaseIsolationController = LabReleaseIsolationController(activity),
    private val overrideStore: LabOverrideStore = LabOverrideStore(activity),
    private val clock: () -> Long = System::currentTimeMillis,
    private val clipboardWriter: (String, String) -> Unit = { label, text ->
        val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText(label, text))
    },
    private val browserLauncher: (String) -> Unit = { url ->
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    },
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeSessionEngine: LabSessionCaptureEngine? = null
    private var sessionNotification: LabSessionCaptureNotification? = null
    private val sessionTicker = object : Runnable {
        override fun run() {
            val engine = activeSessionEngine ?: return
            when (val current = engine.tick()) {
                is LabSessionCaptureState.RECORDING -> {
                    uiState = uiState.copy(sessionCaptureState = current)
                    mainHandler.postDelayed(this, 1_000L)
                }
                is LabSessionCaptureState.COMPLETED -> {
                    finishSessionCapture(current)
                }
                LabSessionCaptureState.IDLE -> {
                    uiState = uiState.copy(sessionCaptureState = LabSessionCaptureState.IDLE)
                }
            }
        }
    }
    private val listState = LazyListState(
        savedState?.getInt("lab_workbench_scroll_index", 0) ?: 0,
        savedState?.getInt("lab_workbench_scroll_offset", 0) ?: 0,
    )
    private var lastExportedBundlePath: String? = savedState?.getString("lab_last_exported_path")

    internal var uiState by mutableStateOf(
        LabWorkbenchUiState(
            privilegedConnected = runCatching { bridge.isConnected() }.getOrDefault(false),
            recentBundles = runCatching { repository.listRecent() }.getOrDefault(emptyList()),
            lastDownloadResult = savedState?.getString("lab_last_download_name")?.let { name ->
                val readable = savedState.getString("lab_last_download_path") ?: "Download/ReMRSS-Lab/$name"
                LabDownloadResult(name, readable)
            },
            statusNotice = savedState?.getString("lab_status_notice"),
            isolationSnapshot = runCatching { isolationController.refresh() }.getOrNull(),
            overrides = runCatching { overrideStore.current() }.getOrDefault(LabCompatibilityOverrides()),
            activeOverridesCount = runCatching { overrideStore.activeOverrides().size }.getOrDefault(0),
            showingOverridesPanel = savedState?.getBoolean("lab_showing_overrides", false) ?: false,
        ),
    )
        private set

    fun refresh() {
        val currentOverrides = runCatching { overrideStore.current() }.getOrDefault(LabCompatibilityOverrides())
        val activeCount = runCatching { overrideStore.activeOverrides().size }.getOrDefault(0)
        uiState = uiState.copy(
            privilegedConnected = runCatching { bridge.isConnected() }.getOrDefault(false),
            recentBundles = runCatching { repository.listRecent() }.getOrDefault(emptyList()),
            isolationSnapshot = runCatching { isolationController.refresh() }.getOrNull(),
            overrides = currentOverrides,
            activeOverridesCount = activeCount,
        )
    }

    @Composable
    fun HomeBanner(dark: Boolean) {
        val snapshot = uiState.isolationSnapshot ?: return
        if (snapshot.showPersistentRestoreBanner || snapshot.showConflictWarningBanner) {
            LabIsolationStatusBanner(
                snapshot = snapshot,
                dark = dark,
                onRestore = actions::restoreFormalRelease,
            )
        }
    }

    fun saveState(bundle: Bundle) {
        bundle.putInt("lab_workbench_scroll_index", listState.firstVisibleItemIndex)
        bundle.putInt("lab_workbench_scroll_offset", listState.firstVisibleItemScrollOffset)
        lastExportedBundlePath?.let { bundle.putString("lab_last_exported_path", it) }
        uiState.lastDownloadResult?.let {
            bundle.putString("lab_last_download_name", it.fileName)
            bundle.putString("lab_last_download_path", it.readablePath)
        }
        uiState.statusNotice?.let { bundle.putString("lab_status_notice", it) }
        bundle.putBoolean("lab_showing_overrides", uiState.showingOverridesPanel)
    }

    fun consumeBack(): Boolean {
        if (uiState.pendingDeleteBundle != null) {
            uiState = uiState.copy(pendingDeleteBundle = null)
            return true
        }
        if (uiState.showingOverridesPanel) {
            uiState = uiState.copy(showingOverridesPanel = false)
            return true
        }
        if (uiState.preview != null) {
            uiState = uiState.copy(draft = null, preview = null, selectedPaths = emptySet(), expandedPaths = emptySet())
            return true
        }
        return false
    }

    fun close() {
        mainHandler.removeCallbacks(sessionTicker)
        activeSessionEngine?.cancel()
        sessionNotification?.hide()
        sessionNotification = null
        activeSessionEngine = null
        executor.shutdownNow()
    }

    private fun finishSessionCapture(completed: LabSessionCaptureState.COMPLETED) {
        mainHandler.removeCallbacks(sessionTicker)
        sessionNotification?.hide()
        sessionNotification = null
        activeSessionEngine = null
        uiState = uiState.copy(sessionCaptureState = LabSessionCaptureState.IDLE)
        openDraftPreview(completed.draft)
    }

    private fun buildWindowedDiagnosticsSlice(startedAtMs: Long, endedAtMs: Long): LabSessionDiagnosticsSlice {
        return buildLabWindowedDiagnosticsSlice(activity, startedAtMs, endedAtMs)
    }

    fun openDraftPreview(draft: LabBundleDraft) {
        val preview = packager.preview(draft)
        val initialSelected = preview.entries.filter { it.selected }.map { it.path }.toSet()
        uiState = uiState.copy(
            probing = false,
            draft = draft,
            preview = preview,
            selectedPaths = initialSelected,
            expandedPaths = emptySet(),
            errorNotice = null,
            statusNotice = null,
        )
    }

    private fun recordLabFailure(
        stage: FailureDiagnostics.Stage,
        reason: FailureDiagnostics.Reason,
        feature: FailureDiagnostics.Feature = FailureDiagnostics.Feature.DISPLAY,
    ) {
        FailureDiagnostics.record(
            activity,
            FailureDiagnostics.Record(
                operationId = UUID.randomUUID().toString(),
                timestampMs = clock(),
                feature = feature,
                entry = FailureDiagnostics.Entry.PAGE,
                stage = stage,
                outcome = FailureDiagnostics.Outcome.FAILED,
                reason = reason,
                evidence = emptySet(),
            ),
        )
    }

    private fun buildBundleFromPreview(): LabStoredBundle? {
        val draft = uiState.draft ?: return null
        val selected = uiState.selectedPaths
        val tempFile = File(activity.cacheDir, buildBundleFileName(draft))
        val latestIsolation = runCatching {
            isolationController.refresh()
            isolationController.currentState()
        }.getOrDefault(draft.releaseIsolation)
        packager.writeZip(draft, selected, tempFile, releaseIsolationOverride = latestIsolation)
        val stored = repository.store(tempFile, tempFile.name)
        tempFile.delete()
        lastExportedBundlePath = stored.file.absolutePath
        uiState = uiState.copy(recentBundles = repository.listRecent(), errorNotice = null)
        return stored
    }

    private fun buildBundleFileName(draft: LabBundleDraft): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(clock()))
        val modelSlug = draft.device.model.ifBlank { "device" }
            .replace(Regex("[^A-Za-z0-9._-]+"), "-")
            .trim('-')
            .take(28)
            .ifBlank { "device" }
        val modeSlug = draft.captureMode.lowercase(Locale.US)
        return "remrss-lab-$modeSlug-$modelSlug-$stamp.zip"
    }

    private val actions = object : LabWorkbenchActions {
        override fun runDeviceProbe() {
            if (uiState.probing) return
            uiState = uiState.copy(probing = true, errorNotice = null, statusNotice = null)
            executor.execute {
                runCatching {
                    val engine = LabDeviceProbeEngine(
                        bridge = bridge,
                        clock = clock,
                        metadataProvider = AndroidLabProbeMetadataProvider(activity),
                        releaseIsolationProvider = isolationController,
                        activeOverridesProvider = StoredLabActiveOverridesProvider(overrideStore),
                        failureDiagnostics = {
                            runCatching { FailureDiagnostics.report(activity).toString(2) }.getOrNull()
                        },
                    )
                    engine.capture()
                }.onSuccess { draft ->
                    activity.runOnUiThread { openDraftPreview(draft) }
                }.onFailure { error ->
                    recordLabFailure(FailureDiagnostics.Stage.CAPTURE, FailureDiagnostics.Reason.CAPTURE_FAILED)
                    activity.runOnUiThread {
                        uiState = uiState.copy(
                            probing = false,
                            errorNotice = error.javaClass.simpleName,
                        )
                    }
                }
            }
        }

        override fun toggleOptionalFile(path: String) {
            val preview = uiState.preview ?: return
            val entry = preview.entries.firstOrNull { it.path == path } ?: return
            if (!entry.optional) return
            val next = uiState.selectedPaths.toMutableSet()
            if (!next.add(path)) next.remove(path)
            uiState = uiState.copy(selectedPaths = next)
        }

        override fun toggleFilePreview(path: String) {
            val next = uiState.expandedPaths.toMutableSet()
            if (!next.add(path)) next.remove(path)
            uiState = uiState.copy(expandedPaths = next)
        }

        override fun closePreview() {
            uiState = uiState.copy(draft = null, preview = null, selectedPaths = emptySet(), expandedPaths = emptySet())
        }

        override fun shareCurrentPreview() {
            runCatching {
                val stored = buildBundleFromPreview() ?: return
                delivery.share(stored.file)
                val promptRestore = isolationController.onBundleExported()
                uiState = uiState.copy(
                    statusNotice = stored.fileName,
                    errorNotice = null,
                    isolationSnapshot = runCatching { isolationController.refresh() }.getOrNull(),
                    showPostExportRestoreDialog = promptRestore,
                )
            }.onFailure { error ->
                recordLabFailure(FailureDiagnostics.Stage.HANDOFF, FailureDiagnostics.Reason.STORAGE_FAILED)
                uiState = uiState.copy(errorNotice = error.message ?: error.javaClass.simpleName)
            }
        }

        override fun saveCurrentPreviewToDownloads() {
            runCatching {
                val stored = buildBundleFromPreview() ?: return
                val result = delivery.saveToDownloads(stored.file)
                val promptRestore = isolationController.onBundleExported()
                uiState = uiState.copy(
                    lastDownloadResult = result,
                    statusNotice = result.readablePath,
                    errorNotice = null,
                    isolationSnapshot = runCatching { isolationController.refresh() }.getOrNull(),
                    showPostExportRestoreDialog = promptRestore,
                )
            }.onFailure { error ->
                recordLabFailure(FailureDiagnostics.Stage.SAVE, FailureDiagnostics.Reason.STORAGE_FAILED)
                uiState = uiState.copy(errorNotice = error.message ?: error.javaClass.simpleName)
            }
        }

        override fun openGitHubIssueHelper() {
            val draft = uiState.draft ?: return
            val preview = uiState.preview ?: return
            runCatching {
                val selectedPreview = preview.copy(
                    entries = preview.entries.map { it.copy(selected = it.path in uiState.selectedPaths) },
                    totalSelectedBytes = preview.entries.filter { it.path in uiState.selectedPaths }.sumOf { it.sizeBytes.toLong() },
                )
                val summary = LabGitHubSummaryHelper.create(draft, selectedPreview)
                clipboardWriter("remrss_lab_summary", summary.text)
                browserLauncher(summary.issueUrl)
                uiState = uiState.copy(statusNotice = "已复制脱敏摘要并打开新建 Issue 页面", errorNotice = null)
            }.onFailure { error ->
                uiState = uiState.copy(errorNotice = error.message ?: error.javaClass.simpleName)
            }
        }

        override fun copyFileName(fileName: String) {
            clipboardWriter("remrss_lab_filename", fileName)
            uiState = uiState.copy(statusNotice = fileName)
        }

        override fun dismissDownloadReceipt() {
            uiState = uiState.copy(lastDownloadResult = null)
        }

        override fun reshareStoredBundle(bundle: LabStoredBundle) {
            runCatching {
                delivery.share(bundle.file)
                val promptRestore = isolationController.onBundleExported()
                uiState = uiState.copy(
                    statusNotice = bundle.fileName,
                    errorNotice = null,
                    isolationSnapshot = runCatching { isolationController.refresh() }.getOrNull(),
                    showPostExportRestoreDialog = promptRestore,
                )
            }.onFailure { error ->
                recordLabFailure(FailureDiagnostics.Stage.HANDOFF, FailureDiagnostics.Reason.STORAGE_FAILED)
                uiState = uiState.copy(errorNotice = error.message ?: error.javaClass.simpleName)
            }
        }

        override fun saveStoredBundleToDownloads(bundle: LabStoredBundle) {
            runCatching {
                val result = delivery.saveToDownloads(bundle.file)
                val promptRestore = isolationController.onBundleExported()
                uiState = uiState.copy(
                    lastDownloadResult = result,
                    statusNotice = result.readablePath,
                    errorNotice = null,
                    isolationSnapshot = runCatching { isolationController.refresh() }.getOrNull(),
                    showPostExportRestoreDialog = promptRestore,
                )
            }.onFailure { error ->
                recordLabFailure(FailureDiagnostics.Stage.SAVE, FailureDiagnostics.Reason.STORAGE_FAILED)
                uiState = uiState.copy(errorNotice = error.message ?: error.javaClass.simpleName)
            }
        }

        override fun requestDeleteBundle(bundle: LabStoredBundle) {
            uiState = uiState.copy(pendingDeleteBundle = bundle)
        }

        override fun confirmDeleteBundle() {
            val target = uiState.pendingDeleteBundle ?: return
            repository.delete(target.fileName)
            uiState = uiState.copy(
                pendingDeleteBundle = null,
                recentBundles = repository.listRecent(),
            )
        }

        override fun cancelDeleteBundle() {
            uiState = uiState.copy(pendingDeleteBundle = null)
        }

        override fun requestEnableIsolation() {
            uiState = uiState.copy(showIsolationConfirmDialog = true)
        }

        override fun confirmEnableIsolation() {
            val snapshot = isolationController.enableIsolation(confirmed = true)
            if (snapshot.lastError != null) {
                recordLabFailure(
                    FailureDiagnostics.Stage.APPLY,
                    FailureDiagnostics.Reason.PERMISSION_DENIED,
                    FailureDiagnostics.Feature.PRIVILEGE,
                )
            }
            uiState = uiState.copy(
                showIsolationConfirmDialog = false,
                isolationSnapshot = snapshot,
                errorNotice = snapshot.lastError,
            )
        }

        override fun dismissIsolationConfirm() {
            uiState = uiState.copy(showIsolationConfirmDialog = false)
        }

        override fun restoreFormalRelease() {
            val snapshot = isolationController.restoreFormalRelease()
            if (snapshot.lastError != null) {
                recordLabFailure(
                    FailureDiagnostics.Stage.RESTORE,
                    FailureDiagnostics.Reason.PERMISSION_DENIED,
                    FailureDiagnostics.Feature.PRIVILEGE,
                )
            }
            uiState = uiState.copy(
                showPostExportRestoreDialog = false,
                isolationSnapshot = snapshot,
                errorNotice = snapshot.lastError,
            )
        }

        override fun dismissPostExportRestore() {
            uiState = uiState.copy(showPostExportRestoreDialog = false)
        }

        override fun startSessionCapture() {
            if (activeSessionEngine != null) return
            val source = LabPrivilegedSessionCaptureSource(bridge) { startedAtMs, _ ->
                TaskServiceManager.readWindowedLogcatForLab(startedAtMs).orEmpty()
            }
            val engine = LabSessionCaptureEngine(
                source = source,
                clock = clock,
                timer = AndroidLabSessionTimer(),
                metadataProvider = AndroidLabProbeMetadataProvider(activity),
                diagnosticsProvider = ::buildWindowedDiagnosticsSlice,
                releaseIsolationProvider = isolationController,
                activeOverridesProvider = StoredLabActiveOverridesProvider(overrideStore),
                completionExecutor = { runnable -> executor.execute(runnable) },
                onAutoStopped = { completed ->
                    activity.runOnUiThread { finishSessionCapture(completed) }
                },
            )
            val notification = LabSessionCaptureNotification(
                context = activity,
                stopCapture = { activity.runOnUiThread { stopSessionCapture() } },
                clock = clock,
            )
            runCatching {
                val recording = engine.start()
                activeSessionEngine = engine
                sessionNotification = notification
                runCatching { notification.showRecording(recording) }
                uiState = uiState.copy(sessionCaptureState = recording, errorNotice = null, statusNotice = null)
                mainHandler.removeCallbacks(sessionTicker)
                mainHandler.postDelayed(sessionTicker, 1_000L)
            }.onFailure { error ->
                notification.hide()
                uiState = uiState.copy(errorNotice = error.message ?: error.javaClass.simpleName)
            }
        }

        override fun stopSessionCapture() {
            val engine = activeSessionEngine ?: return
            executor.execute {
                runCatching { engine.stop("USER_STOP") }
                    .onSuccess { completed ->
                        activity.runOnUiThread { finishSessionCapture(completed) }
                    }
                    .onFailure { error ->
                        activity.runOnUiThread {
                            mainHandler.removeCallbacks(sessionTicker)
                            sessionNotification?.hide()
                            sessionNotification = null
                            activeSessionEngine = null
                            uiState = uiState.copy(
                                sessionCaptureState = LabSessionCaptureState.IDLE,
                                errorNotice = error.message ?: error.javaClass.simpleName,
                            )
                        }
                    }
            }
        }

        override fun openOverridesPanel() {
            uiState = uiState.copy(
                showingOverridesPanel = true,
                overrides = overrideStore.current(),
                activeOverridesCount = overrideStore.activeOverrides().size,
            )
            executor.execute {
                val compatRaw = runCatching { bridge.getCompatibilityDiagnosticsRaw() }.getOrNull()
                val dumpsysDisplay = runCatching { bridge.runShellReadOnly("dumpsys display") }.getOrNull()
                val getevent = runCatching { bridge.runShellReadOnly("getevent -pl") }.getOrNull()
                val displays = (LabCompatibilityOverrides.parseDiscoveredDisplayCandidates(compatRaw) +
                    LabCompatibilityOverrides.parseDiscoveredDisplayCandidates(dumpsysDisplay)).distinct().sorted()
                val touches = (LabCompatibilityOverrides.parseDiscoveredTouchCandidates(compatRaw) +
                    LabCompatibilityOverrides.parseDiscoveredTouchCandidates(getevent)).distinct().sorted()
                activity.runOnUiThread {
                    uiState = uiState.copy(
                        discoveredDisplayCandidates = displays,
                        discoveredTouchCandidates = touches,
                    )
                }
            }
        }

        override fun attachSessionScreenshot() {
            val engine = activeSessionEngine ?: return
            executor.execute {
                val png = TaskServiceManager.captureRearScreenshotPngForLab()
                if (png == null || png.isEmpty()) {
                    recordLabFailure(
                        FailureDiagnostics.Stage.CAPTURE,
                        FailureDiagnostics.Reason.CAPTURE_FAILED,
                        FailureDiagnostics.Feature.SCREENSHOT,
                    )
                    activity.runOnUiThread {
                        uiState = uiState.copy(errorNotice = "未能采集当前背屏截图（需已连接 Shizuku/Root 且背屏可截屏）")
                    }
                    return@execute
                }
                val updated = runCatching {
                    attachLabScreenshot(engine, clock(), png) {
                        recordLabScreenshotFailure(activity, clock())
                    }
                }
                if (updated.isFailure) {
                    val error = updated.exceptionOrNull()
                    activity.runOnUiThread {
                        uiState = uiState.copy(errorNotice = error?.message ?: "截图数据无效，未附加到采样包")
                    }
                    return@execute
                }
                val updatedState = updated.getOrThrow()
                activity.runOnUiThread {
                    when (updatedState) {
                        is LabSessionCaptureState.RECORDING ->
                            uiState = uiState.copy(
                                sessionCaptureState = updatedState,
                                statusNotice = "已附加可选截图（预览页默认不勾选）",
                                errorNotice = null,
                            )
                        is LabSessionCaptureState.COMPLETED -> finishSessionCapture(updatedState)
                        LabSessionCaptureState.IDLE -> Unit
                    }
                }
            }
        }

        override fun closeOverridesPanel() {
            uiState = uiState.copy(showingOverridesPanel = false)
        }

        override fun updateOverrides(overrides: LabCompatibilityOverrides) {
            overrideStore.save(overrides)
            uiState = uiState.copy(
                overrides = overrideStore.current(),
                activeOverridesCount = overrideStore.activeOverrides().size,
            )
        }

        override fun resetAllOverrides() {
            overrideStore.resetAll()
            uiState = uiState.copy(
                overrides = overrideStore.current(),
                activeOverridesCount = 0,
            )
        }
    }

    @Composable
    fun Content(onBack: () -> Unit, active: Boolean) {
        val strings = remember(activity) { LabWorkbenchStrings.fromContext(activity) }
        LabWorkbenchScreen(
            state = uiState,
            strings = strings,
            actions = actions,
            listState = listState,
            onBack = {
                if (!consumeBack()) onBack()
            },
        )
    }
}

/** Pure, testable Compose surface for the `.compat` L2 lab workbench and pre-export preview. */
@Composable
internal fun LabWorkbenchScreen(
    state: LabWorkbenchUiState,
    strings: LabWorkbenchStrings,
    actions: LabWorkbenchActions,
    onBack: () -> Unit,
    listState: LazyListState = remember { LazyListState() },
    dark: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    topBannerSlot: (@Composable () -> Unit)? = null,
    sessionCaptureSlot: (@Composable () -> Unit)? = null,
    overridesSlot: (@Composable () -> Unit)? = null,
) {
    val showingPreview = state.preview != null && state.draft != null
    if (state.showingOverridesPanel && !showingPreview) {
        LabOverridesScreen(
            overrides = state.overrides,
            activeCount = state.activeOverridesCount,
            discoveredDisplayCandidates = state.discoveredDisplayCandidates,
            discoveredTouchCandidates = state.discoveredTouchCandidates,
            onUpdate = actions::updateOverrides,
            onResetAll = actions::resetAllOverrides,
            onBack = actions::closeOverridesPanel,
            dark = dark,
        )
        return
    }
    val title = if (showingPreview) strings.previewTitle else strings.pageTitle

    AppPageContent(
        title = title,
        back = {
            if (showingPreview) actions.closePreview() else onBack()
        },
        backTag = "lab_workbench_back",
        scrollState = listState,
    ) { modifier, header ->
        LazyColumn(
            modifier = modifier.testTag(if (showingPreview) "lab_preview_list" else "lab_workbench_list"),
            state = listState,
            contentPadding = PaddingValues(20.dp, header + 12.dp, 20.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (topBannerSlot != null) {
                item("top_banner") { topBannerSlot() }
            } else if (state.isolationSnapshot != null &&
                (state.isolationSnapshot.showPersistentRestoreBanner || state.isolationSnapshot.showConflictWarningBanner)
            ) {
                item("isolation_status_banner") {
                    LabIsolationStatusBanner(
                        snapshot = state.isolationSnapshot,
                        dark = dark,
                        onRestore = actions::restoreFormalRelease,
                    )
                }
            }

            if (state.lastDownloadResult != null) {
                item("download_receipt") {
                    DownloadReceiptCard(
                        result = state.lastDownloadResult,
                        strings = strings,
                        onCopyFileName = { actions.copyFileName(state.lastDownloadResult.fileName) },
                        onDismiss = actions::dismissDownloadReceipt,
                    )
                }
            }

            if (!state.errorNotice.isNullOrBlank()) {
                item("error_notice") {
                    AppCard(Modifier.testTag("lab_error_notice")) {
                        Text(
                            text = state.errorNotice,
                            fontSize = 13.sp,
                            color = AppPalette.destructive(),
                            modifier = Modifier
                                .padding(horizontal = 18.dp, vertical = 14.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }

            if (showingPreview) {
                val preview = state.preview ?: return@LazyColumn
                item("preview_privacy") {
                    AppCard(Modifier.testTag("lab_preview_summary_card")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val selectedEntries = preview.entries.filter { it.path in state.selectedPaths }
                            val selectedBytes = selectedEntries.sumOf { it.sizeBytes.toLong() }
                            Text(
                                text = strings.previewPrivacy,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = AppPalette.secondary(),
                            )
                            Text(
                                text = "${selectedEntries.size} / ${preview.entries.size} · ${formatLabSize(selectedBytes)}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = AppPalette.text(),
                                modifier = Modifier.testTag("lab_preview_totals"),
                            )
                            val redactionSummary = preview.redactionCounts.toSortedMap().entries
                                .filter { it.value > 0 }
                                .joinToString(" · ") { "${it.key}: ${it.value}" }
                            if (redactionSummary.isNotEmpty()) {
                                Text(
                                    text = redactionSummary,
                                    fontSize = 12.sp,
                                    color = AppPalette.secondary(),
                                    modifier = Modifier.testTag("lab_preview_redaction_summary"),
                                )
                            }
                        }
                    }
                }

                if (preview.knownGaps.isNotEmpty()) {
                    item("known_gaps_section") { AppSection(strings.knownGapsTitle) }
                    item("known_gaps_card") {
                        AppCard(Modifier.testTag("lab_known_gaps_card")) {
                            preview.knownGaps.forEachIndexed { index, gap ->
                                if (index > 0) AppDivider()
                                AppRow(
                                    title = gap.probe,
                                    summary = "${gap.reason} · ${gap.detail}",
                                )
                            }
                        }
                    }
                }

                item("files_section") { AppSection(strings.previewTitle) }
                itemsIndexed(preview.entries, key = { _, item -> item.path }) { _, entry ->
                    val imageBytes = state.draft?.entries?.firstOrNull { it.path == entry.path }
                        ?.takeIf { it.category == "attachment" }?.content
                    PreviewEntryCard(
                        entry = entry,
                        checked = entry.path in state.selectedPaths,
                        expanded = entry.path in state.expandedPaths,
                        optionalLabel = strings.optionalAttachmentLabel,
                        imagePreviewUnavailable = strings.imagePreviewUnavailable,
                        imageBytes = imageBytes,
                        onToggleOptional = { actions.toggleOptionalFile(entry.path) },
                        onToggleExpand = { actions.toggleFilePreview(entry.path) },
                    )
                }

                item("delivery_actions") {
                    AppCard(Modifier.testTag("lab_delivery_actions_card")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AppActionPair(
                                secondary = strings.saveDownloadsAction,
                                onSecondary = actions::saveCurrentPreviewToDownloads,
                                primary = strings.shareAction,
                                onPrimary = actions::shareCurrentPreview,
                                secondaryModifier = Modifier.testTag("lab_export_save_downloads_button"),
                                primaryModifier = Modifier.testTag("lab_export_share_button"),
                                primaryEnabled = state.selectedPaths.isNotEmpty(),
                                secondaryEnabled = state.selectedPaths.isNotEmpty(),
                            )
                            TextButton(
                                text = strings.openIssueAction,
                                onClick = actions::openGitHubIssueHelper,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("lab_export_github_issue_button"),
                                minHeight = 48.dp,
                                cornerRadius = 16.dp,
                                colors = ButtonDefaults.textButtonColors(),
                            )
                        }
                    }
                }
            } else {
                item("disclaimer") {
                    LabDisclaimerBanner(
                        dark = dark,
                        title = strings.disclaimerTitle,
                        body = strings.disclaimerBody,
                    )
                }

                item("probe_card") {
                    AppCard(Modifier.testTag("lab_probe_card")) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = strings.probeAction,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AppPalette.text(),
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = if (state.probing) strings.probeRunning else strings.previewPrivacy,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = AppPalette.secondary(),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (state.probing) {
                                LinearProgressIndicator(
                                    progress = null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("lab_probe_progress"),
                                )
                            }
                            TextButton(
                                text = if (state.probing) strings.probeRunning else strings.probeAction,
                                onClick = actions::runDeviceProbe,
                                enabled = !state.probing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("lab_probe_start_button"),
                                minHeight = 48.dp,
                                cornerRadius = 16.dp,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                        }
                    }
                }

                if (sessionCaptureSlot != null) {
                    item("session_capture_slot") { sessionCaptureSlot() }
                } else {
                    item("session_capture_card") {
                        LabSessionCaptureCard(
                            sessionState = state.sessionCaptureState,
                            onStartCapture = actions::startSessionCapture,
                            onStopCapture = actions::stopSessionCapture,
                            onAttachScreenshot = actions::attachSessionScreenshot,
                        )
                    }
                }

                if (overridesSlot != null) {
                    item("overrides_slot") { overridesSlot() }
                } else {
                    item("overrides_entry_card") {
                        LabOverridesEntryCard(
                            activeCount = state.activeOverridesCount,
                            onOpenOverrides = actions::openOverridesPanel,
                        )
                    }
                }

                if (state.isolationSnapshot != null) {
                    item("isolation_control_card") {
                        LabIsolationControlCard(
                            snapshot = state.isolationSnapshot,
                            onRequestEnable = actions::requestEnableIsolation,
                            onRestore = actions::restoreFormalRelease,
                        )
                    }
                }

                item("recent_section") { AppSection(strings.recentTitle) }
                if (state.recentBundles.isEmpty()) {
                    item("recent_empty") {
                        AppCard(Modifier.testTag("lab_recent_empty_card")) {
                            AppRow(
                                title = strings.recentTitle,
                                summary = "0 / 5",
                            )
                        }
                    }
                } else {
                    item("recent_list") {
                        AppCard(Modifier.testTag("lab_recent_bundles_card")) {
                            state.recentBundles.forEachIndexed { index, bundle ->
                                if (index > 0) AppDivider()
                                StoredBundleRow(
                                    bundle = bundle,
                                    strings = strings,
                                    onReshare = { actions.reshareStoredBundle(bundle) },
                                    onSaveDownloads = { actions.saveStoredBundleToDownloads(bundle) },
                                    onDelete = { actions.requestDeleteBundle(bundle) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val deleteTarget = state.pendingDeleteBundle
    WindowDialog(
        show = deleteTarget != null,
        title = strings.deleteAction,
        onDismissRequest = actions::cancelDeleteBundle,
    ) {
        if (deleteTarget != null) {
            AppDialogDecisionContent(
                footer = {
                    AppActionPair(
                        secondary = strings.cancelAction,
                        onSecondary = actions::cancelDeleteBundle,
                        primary = strings.deleteAction,
                        onPrimary = actions::confirmDeleteBundle,
                        secondaryModifier = Modifier.testTag("lab_delete_cancel_button"),
                        primaryModifier = Modifier.testTag("lab_delete_confirm_button"),
                        destructive = true,
                    )
                },
            ) {
                Text(
                    text = deleteTarget.fileName,
                    fontSize = 14.sp,
                    color = AppPalette.secondary(),
                )
            }
        }
    }

    LabIsolationConfirmDialog(
        show = state.showIsolationConfirmDialog,
        formalPackageName = state.isolationSnapshot?.formalPackageName ?: FORMAL_PACKAGE_NAME,
        onConfirm = actions::confirmEnableIsolation,
        onDismiss = actions::dismissIsolationConfirm,
    )

    LabPostExportRestoreDialog(
        show = state.showPostExportRestoreDialog,
        onRestoreNow = actions::restoreFormalRelease,
        onKeepIsolated = actions::dismissPostExportRestore,
    )
}

@Composable
private fun DownloadReceiptCard(
    result: LabDownloadResult,
    strings: LabWorkbenchStrings,
    onCopyFileName: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppCard(Modifier.testTag("lab_download_receipt_card")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = strings.downloadPathTemplate.replace("%1\$s", result.fileName),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = AppPalette.text(),
                modifier = Modifier
                    .testTag("lab_download_receipt_path")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                text = result.readablePath,
                fontSize = 12.sp,
                color = AppPalette.secondary(),
            )
            AppActionPair(
                secondary = strings.cancelAction,
                onSecondary = onDismiss,
                primary = strings.copyFilenameAction,
                onPrimary = onCopyFileName,
                primaryModifier = Modifier.testTag("lab_copy_filename_button"),
                secondaryModifier = Modifier.testTag("lab_dismiss_receipt_button"),
            )
        }
    }
}

@Composable
private fun PreviewEntryCard(
    entry: LabBundlePreviewEntry,
    checked: Boolean,
    expanded: Boolean,
    optionalLabel: String,
    imagePreviewUnavailable: String,
    imageBytes: ByteArray?,
    onToggleOptional: () -> Unit,
    onToggleExpand: () -> Unit,
) {
    AppCard(Modifier.testTag("lab_preview_file_${entry.path}")) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = entry.textPreview != null || imageBytes != null, onClick = onToggleExpand)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (entry.optional) {
                    Checkbox(
                        state = if (checked) ToggleableState.On else ToggleableState.Off,
                        onClick = onToggleOptional,
                        modifier = Modifier.testTag("lab_optional_checkbox_${entry.path}"),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = entry.path,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = AppPalette.text(),
                        maxLines = 2,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                    val meta = buildString {
                        append(entry.category)
                        append(" · ")
                        append(formatLabSize(entry.sizeBytes.toLong()))
                        if (entry.optional) {
                            append(" · ")
                            append(optionalLabel)
                        }
                    }
                    Text(
                        text = meta,
                        fontSize = 12.sp,
                        color = AppPalette.secondary(),
                    )
                }
            }
            AppSettingsReveal(visible = expanded && (entry.textPreview != null || imageBytes != null)) {
                if (imageBytes != null) {
                    val thumbnail = remember(entry.path, imageBytes) { decodeLabScreenshotPreview(imageBytes) }
                    AppDivider()
                    if (thumbnail != null) {
                        Image(
                            bitmap = thumbnail.asImageBitmap(),
                            contentDescription = optionalLabel,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                                .testTag("lab_preview_image_${entry.path}"),
                        )
                    } else {
                        Text(
                            text = imagePreviewUnavailable,
                            fontSize = 13.sp,
                            color = AppPalette.secondary(),
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        )
                    }
                } else {
                    val fullText = entry.textPreview.orEmpty()
                    val initialLimit = 12_000
                    var showFullContent by remember(entry.path) { mutableStateOf(false) }
                    val visibleText = if (showFullContent || fullText.length <= initialLimit) {
                        fullText
                    } else {
                        fullText.take(initialLimit)
                    }
                    AppDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(AppPalette.text().copy(alpha = 0.04f))
                                .heightIn(max = if (showFullContent) 420.dp else 220.dp)
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp)
                                .testTag("lab_preview_content_${entry.path}"),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = visibleText,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = AppPalette.text(),
                                )
                            }
                        }
                        if (!showFullContent && fullText.length > initialLimit) {
                            TextButton(
                                text = "展开完整脱敏内容（共 ${fullText.length} 字符）",
                                onClick = { showFullContent = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("lab_preview_show_full_${entry.path}"),
                                minHeight = 48.dp,
                                cornerRadius = 14.dp,
                                colors = ButtonDefaults.textButtonColors(),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun decodeLabScreenshotPreview(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (bounds.outWidth / sampleSize > 960 || bounds.outHeight / sampleSize > 960) sampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = sampleSize
    })
}

internal fun attachLabScreenshot(
    engine: LabSessionCaptureEngine,
    capturedAtMs: Long,
    pngBytes: ByteArray,
    onFailure: () -> Unit,
): LabSessionCaptureState {
    try {
        val decoded = decodeLabScreenshotPreview(pngBytes)
            ?: throw IllegalArgumentException("截图数据无效，未附加到采样包")
        decoded.recycle()
        return engine.attachScreenshot("rear_shot_$capturedAtMs", pngBytes)
    } catch (error: Exception) {
        onFailure()
        throw error
    }
}

internal fun recordLabScreenshotFailure(context: Context, timestampMs: Long): String {
    val operationId = UUID.randomUUID().toString()
    FailureDiagnostics.record(
        context,
        FailureDiagnostics.Record(
            operationId = operationId,
            timestampMs = timestampMs,
            feature = FailureDiagnostics.Feature.SCREENSHOT,
            entry = FailureDiagnostics.Entry.PAGE,
            stage = FailureDiagnostics.Stage.CAPTURE,
            outcome = FailureDiagnostics.Outcome.FAILED,
            reason = FailureDiagnostics.Reason.CAPTURE_FAILED,
            evidence = emptySet(),
        ),
    )
    return operationId
}

internal fun buildLabWindowedDiagnosticsSlice(
    context: Context,
    startedAtMs: Long,
    endedAtMs: Long,
): LabSessionDiagnosticsSlice {
    val full = runCatching { FailureDiagnostics.report(context, endedAtMs) }.getOrNull()
        ?: return LabSessionDiagnosticsSlice("{\"records\":[]}", emptyList())
    val allRecords = full.optJSONArray("records") ?: JSONArray()
    val windowRecords = JSONArray()
    val operationIds = linkedSetOf<String>()
    for (index in 0 until allRecords.length()) {
        val record = allRecords.optJSONObject(index) ?: continue
        if (record.optLong("timestampMs", -1L) in startedAtMs..endedAtMs) {
            windowRecords.put(record)
            record.optString("operationId").takeIf(String::isNotBlank)?.let(operationIds::add)
        }
    }
    val slice = JSONObject()
        .put("schemaVersion", full.optInt("schemaVersion", 1))
        .put("windowStartMs", startedAtMs)
        .put("windowEndMs", endedAtMs)
        .put("records", windowRecords)
    return LabSessionDiagnosticsSlice(slice.toString(2), operationIds.toList())
}

@Composable
private fun StoredBundleRow(
    bundle: LabStoredBundle,
    strings: LabWorkbenchStrings,
    onReshare: () -> Unit,
    onSaveDownloads: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .testTag("lab_recent_item_${bundle.fileName}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = bundle.fileName,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = AppPalette.text(),
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
        val details = buildList {
            bundle.captureMode?.let { add(it) }
            bundle.deviceModel?.let { add(it) }
            add(formatLabSize(bundle.sizeBytes))
        }.joinToString(" · ")
        Text(
            text = details,
            fontSize = 12.sp,
            color = AppPalette.secondary(),
        )
        AppActionPair(
            secondary = strings.saveDownloadsAction,
            onSecondary = onSaveDownloads,
            primary = strings.reshareAction,
            onPrimary = onReshare,
            secondaryModifier = Modifier.testTag("lab_recent_save_${bundle.fileName}"),
            primaryModifier = Modifier.testTag("lab_recent_reshare_${bundle.fileName}"),
            emphasizePrimary = false,
        )
        TextButton(
            text = strings.deleteAction,
            onClick = onDelete,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lab_recent_delete_${bundle.fileName}"),
            minHeight = 48.dp,
            cornerRadius = 16.dp,
            colors = ButtonDefaults.textButtonColors().copy(
                color = Color.Transparent,
                textColor = AppPalette.destructive(),
            ),
        )
    }
}

internal fun formatLabSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MiB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}
