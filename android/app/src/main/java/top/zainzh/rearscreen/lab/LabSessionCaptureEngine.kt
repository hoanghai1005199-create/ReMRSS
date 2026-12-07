package top.zainzh.rearscreen.lab

import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

const val MAX_SESSION_CAPTURE_DURATION_MS = 180_000L

fun interface LabSessionTimer {
    fun schedule(delayMs: Long, task: () -> Unit): Cancellation

    fun interface Cancellation { fun cancel() }
}

class AndroidLabSessionTimer : LabSessionTimer {
    override fun schedule(delayMs: Long, task: () -> Unit): LabSessionTimer.Cancellation {
        val scheduled = EXECUTOR.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        return LabSessionTimer.Cancellation { scheduled.cancel(false) }
    }

    companion object {
        private val EXECUTOR = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "lab-session-capture-timer").apply { isDaemon = true }
        }
    }
}

interface LabSessionCaptureSource {
    fun captureStateSnapshot(): String
    fun readLogcat(startedAtMs: Long, endedAtMs: Long): String
}

/** Reads only existing read-only privileged bridge methods; it never requests Shizuku or Root. */
class LabPrivilegedSessionCaptureSource(
    private val bridge: LabPrivilegedBridge,
    private val logcatReader: (startedAtMs: Long, endedAtMs: Long) -> String,
) : LabSessionCaptureSource {
    override fun captureStateSnapshot(): String = JSONObject()
        .put("compatibilityDiagnostics", bridge.getCompatibilityDiagnosticsRaw() ?: JSONObject.NULL)
        .put("rearDisplayState", bridge.getRearDisplayStateRaw() ?: JSONObject.NULL)
        .put("rearPhysicalDisplayId", bridge.getRearPhysicalDisplayId() ?: JSONObject.NULL)
        .put("rearCastViewport", bridge.getRearCastViewportRaw() ?: JSONObject.NULL)
        .toString(2)

    override fun readLogcat(startedAtMs: Long, endedAtMs: Long): String =
        logcatReader(startedAtMs, endedAtMs)
}

/** JSON projection and the content-free operation IDs linking records to the same capture window. */
data class LabSessionDiagnosticsSlice(
    val jsonText: String,
    val correlatedOperationIds: List<String>,
)

data class LabOptionalAttachment(val name: String, val pngBytes: ByteArray)

sealed interface LabSessionCaptureState {
    data object IDLE : LabSessionCaptureState

    data class RECORDING(
        val startedAtMs: Long,
        val elapsedMs: Long,
        val remainingMs: Long,
        val attachedScreenshotsCount: Int,
    ) : LabSessionCaptureState

    data class COMPLETED(val draft: LabBundleDraft, val preview: LabBundlePreview) : LabSessionCaptureState
}

/** A single bounded capture at a time; all device reads and time are injectable for deterministic JVM tests. */
class LabSessionCaptureEngine @JvmOverloads constructor(
    private val source: LabSessionCaptureSource,
    private val clock: () -> Long,
    private val timer: LabSessionTimer,
    private val metadataProvider: LabProbeMetadataProvider,
    private val diagnosticsProvider: (startedAtMs: Long, endedAtMs: Long) -> LabSessionDiagnosticsSlice,
    private val releaseIsolationProvider: LabReleaseIsolationProvider = DefaultLabReleaseIsolationProvider,
    private val activeOverridesProvider: LabActiveOverridesProvider = DefaultLabActiveOverridesProvider,
    private val logcatFilter: LabSessionLogcatFilter = LabSessionLogcatFilter(),
    private val packager: LabBundlePackager = LabBundlePackager(),
    private val completionExecutor: (Runnable) -> Unit = { it.run() },
    private val onAutoStopped: ((LabSessionCaptureState.COMPLETED) -> Unit)? = null,
) {
    private var startedAtMs: Long? = null
    private var beforeState: String? = null
    private val screenshots = mutableListOf<LabOptionalAttachment>()
    private var timerCancellation: LabSessionTimer.Cancellation? = null
    private var completed: LabSessionCaptureState.COMPLETED? = null
    private var cancelled = false
    private var pendingAutoStopped: LabSessionCaptureState.COMPLETED? = null

    fun state(): LabSessionCaptureState = tick()

    @Synchronized
    fun start(optionalScreenshots: List<LabOptionalAttachment> = emptyList()): LabSessionCaptureState.RECORDING {
        check(startedAtMs == null && completed == null && !cancelled) { "A capture can be started only once per engine instance." }
        val start = clock()
        val attachments = optionalScreenshots.map(::validatedAttachment)
        require(attachments.map { it.name }.distinct().size == attachments.size) { "Screenshot names must be unique." }
        val snapshot = source.captureStateSnapshot()
        beforeState = snapshot
        startedAtMs = start
        screenshots += attachments
        timerCancellation = timer.schedule(MAX_DURATION_MS) { stopAtDeadline() }
        return recordingState(start, start)
    }

    fun attachScreenshot(name: String, pngBytes: ByteArray): LabSessionCaptureState {
        val result = synchronized(this) {
            val started = checkNotNull(startedAtMs) { "Screenshots can only be attached during recording." }
            completed ?: if (clock() - started >= MAX_DURATION_MS) {
                complete("TIMEOUT_3M", autoStopped = true)
            } else {
                require(screenshots.none { it.name == name }) { "Screenshot names must be unique." }
                screenshots += validatedAttachment(LabOptionalAttachment(name, pngBytes))
                currentRecordingState()
            }
        }
        dispatchAutoStopped()
        return result
    }

    /** Refreshes elapsed state and enforces the deadline even when the scheduler callback is delayed. */
    fun tick(): LabSessionCaptureState {
        val result = synchronized(this) {
            if (cancelled) LabSessionCaptureState.IDLE
            else {
                val start = startedAtMs
                if (start == null) completed ?: LabSessionCaptureState.IDLE
                else if (clock() - start >= MAX_DURATION_MS) complete("TIMEOUT_3M", autoStopped = true)
                else recordingState(start, clock())
            }
        }
        dispatchAutoStopped()
        return result
    }

    fun stop(stopReason: String): LabSessionCaptureState.COMPLETED {
        require(stopReason.isNotBlank()) { "stopReason must not be blank" }
        val result = synchronized(this) {
            completed ?: run {
                val started = checkNotNull(startedAtMs) { "No capture is currently recording." }
                if (clock() - started >= MAX_DURATION_MS) complete("TIMEOUT_3M", autoStopped = true)
                else complete(stopReason, autoStopped = false)
            }
        }
        dispatchAutoStopped()
        return result
    }

    /** Releases the deadline and discards an unfinished capture without producing an archive. */
    @Synchronized
    fun cancel() {
        if (completed != null || cancelled) return
        timerCancellation?.cancel()
        timerCancellation = null
        startedAtMs = null
        beforeState = null
        screenshots.clear()
        cancelled = true
    }

    private fun stopAtDeadline() {
        synchronized(this) {
            val start = startedAtMs ?: return@synchronized
            if (completed == null) {
                val now = clock()
                if (now - start >= MAX_SESSION_CAPTURE_DURATION_MS) complete("TIMEOUT_3M", autoStopped = true)
                else timerCancellation = timer.schedule(MAX_SESSION_CAPTURE_DURATION_MS - (now - start)) { stopAtDeadline() }
            }
        }
        dispatchAutoStopped()
    }

    private fun dispatchAutoStopped() {
        val result = synchronized(this) {
            pendingAutoStopped.also { pendingAutoStopped = null }
        } ?: return
        onAutoStopped?.let { callback -> completionExecutor(Runnable { callback(result) }) }
    }

    private fun complete(stopReason: String, autoStopped: Boolean): LabSessionCaptureState.COMPLETED {
        completed?.let { return it }
        val started = checkNotNull(startedAtMs)
        timerCancellation?.cancel()
        timerCancellation = null
        val ended = clock().coerceAtLeast(started).coerceAtMost(started + MAX_DURATION_MS)
        val after = source.captureStateSnapshot()
        val diagnostics = diagnosticsProvider(started, ended)
        val metadata = metadataProvider.currentMetadata()
        val filtered = logcatFilter.filter(source.readLogcat(started, ended), started, ended)
        val entries = mutableListOf(
            textEntry("snapshots/before_state.json", checkNotNull(beforeState), "snapshot"),
            textEntry("snapshots/after_state.json", after, "snapshot"),
            textEntry("diagnostics/failure_diagnostics.json", diagnostics.jsonText, "diagnostics"),
        )
        var coreTruncated = false
        while (entries.sumOf { it.content.size.toLong() } > MAX_CONTENT_BYTES) {
            val largest = entries.indices.maxByOrNull { entries[it].content.size } ?: break
            val current = entries[largest]
            val excess = entries.sumOf { it.content.size.toLong() } - MAX_CONTENT_BYTES
            val targetBytes = (current.content.size.toLong() - excess - 256L).coerceAtLeast(1024L)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val content = LabJsonTruncation.truncate(current.content.toString(Charsets.UTF_8), targetBytes)
                ?: "{\"truncated\":true}".takeIf { targetBytes >= 18 }
                ?: throw IllegalStateException("Unable to retain valid bounded core capture evidence.")
            val truncated = content.toByteArray(Charsets.UTF_8)
            if (truncated.contentEquals(current.content)) {
                throw IllegalStateException("Core capture evidence could not be reduced within its byte budget.")
            }
            entries[largest] = current.copy(content = truncated)
            coreTruncated = true
        }
        val coreBytes = entries.sumOf { it.content.size.toLong() }
        val availableLogBytes = (MAX_CONTENT_BYTES - coreBytes).coerceAtLeast(0)
        val logContent = retainImportantLogLines(filtered.text, availableLogBytes)
        val truncated = logContent.toByteArray(Charsets.UTF_8).size < filtered.text.toByteArray(Charsets.UTF_8).size
        entries += LabBundleEntry(
            path = "logs/session_logcat.txt",
            content = logContent.toByteArray(Charsets.UTF_8),
            category = "log",
            redacted = true,
            redactionCounts = filtered.redactionCounts,
        )
        screenshots.forEach { attachment ->
            entries += LabBundleEntry(
                path = "attachments/${attachment.name}.png",
                content = attachment.pngBytes.copyOf(),
                category = "attachment",
                optional = true,
                selected = false,
                redacted = false,
                textPreview = null,
            )
        }
        val gaps = buildList {
            if (coreTruncated) add(LabKnownGap(
                "capture_core_evidence", "truncated_size_cap", "Large snapshot or failure records were reduced to preserve the bounded capture budget."
            ))
            if (truncated) add(LabKnownGap(
                "session_logcat", "truncated_size_cap", "Log lines were truncated to preserve the 5 MiB archive limit and required evidence."
            ))
        }
        val draft = LabBundleDraft(
            captureMode = "SESSION_CAPTURE",
            timeWindow = LabTimeWindow(
                Instant.ofEpochMilli(started).toString(), Instant.ofEpochMilli(ended).toString(),
                (ended - started).coerceAtMost(MAX_SESSION_CAPTURE_DURATION_MS), autoStopped, stopReason
            ),
            app = metadata.app,
            device = metadata.device,
            releaseIsolation = releaseIsolationProvider.currentState(),
            activeOverrides = activeOverridesProvider.activeOverrides(),
            entries = entries,
            knownGaps = gaps,
            correlatedOperationIds = diagnostics.correlatedOperationIds.distinct(),
            sizeLimitBytes = MAX_ARCHIVE_BYTES,
        )
        val preview = packager.preview(draft)
        val result = LabSessionCaptureState.COMPLETED(draft, preview)
        completed = result
        if (autoStopped) pendingAutoStopped = result
        return result
    }

    private fun currentRecordingState(): LabSessionCaptureState.RECORDING {
        val started = checkNotNull(startedAtMs)
        return recordingState(started, clock())
    }

    private fun recordingState(started: Long, now: Long): LabSessionCaptureState.RECORDING {
        val elapsed = (now - started).coerceIn(0, MAX_SESSION_CAPTURE_DURATION_MS)
        return LabSessionCaptureState.RECORDING(started, elapsed, MAX_SESSION_CAPTURE_DURATION_MS - elapsed, screenshots.size)
    }

    private fun validatedAttachment(attachment: LabOptionalAttachment): LabOptionalAttachment {
        require(attachment.name.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Screenshot name must be a safe file stem." }
        require(attachment.pngBytes.size >= PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { attachment.pngBytes[it] == PNG_SIGNATURE[it] }) {
            "Screenshot bytes must contain a PNG image."
        }
        return attachment.copy(pngBytes = attachment.pngBytes.copyOf())
    }

    private fun textEntry(path: String, text: String, category: String): LabBundleEntry {
        val redacted = LabRedactor.redact(text)
        return LabBundleEntry(path, redacted.text.toByteArray(Charsets.UTF_8), category, redacted = true,
            redactionCounts = redacted.countsByRule)
    }

    private fun retainImportantLogLines(log: String, budgetBytes: Long): String {
        if (budgetBytes <= 0) return ""
        val lines = log.lineSequence().filter(String::isNotBlank).toList()
        val selectedIndexes = linkedSetOf<Int>()
        var used = 0L
        val errorIndexes = lines.indices.reversed().filter { index ->
            val match = LOG_PRIORITY.find(lines[index])
            match?.groupValues?.get(1)?.firstOrNull()?.let { it in "WEAF" } == true
        }
        fun retain(index: Int) {
            if (index in selectedIndexes) return
            val size = lines[index].toByteArray(Charsets.UTF_8).size.toLong() + 1
            if (used + size <= budgetBytes) {
                selectedIndexes += index
                used += size
            }
        }
        errorIndexes.forEach(::retain)
        lines.indices.reversed().forEach(::retain)
        return selectedIndexes.sorted().joinToString("\n", postfix = if (selectedIndexes.isEmpty()) "" else "\n") { lines[it] }
    }

    companion object {
        const val MAX_DURATION_MS = MAX_SESSION_CAPTURE_DURATION_MS
        const val MAX_ARCHIVE_BYTES = 5L * 1024 * 1024
        private const val MANIFEST_BUDGET_BYTES = 256L * 1024
        private const val MAX_CONTENT_BYTES = MAX_ARCHIVE_BYTES - MANIFEST_BUDGET_BYTES
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private val LOG_PRIORITY = Regex("^([VDIWEAF])/")
    }
}
