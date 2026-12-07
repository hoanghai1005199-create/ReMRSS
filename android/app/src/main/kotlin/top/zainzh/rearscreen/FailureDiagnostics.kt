package top.zainzh.rearscreen

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Typed, host-owned evidence for feature operations. Payload values cannot carry source content. */
internal object FailureDiagnostics {
    private const val WINDOW_MS = 72L * 60 * 60 * 1000
    internal const val AGGREGATE_WINDOW_MS = 15L * 60 * 1000
    private const val MAX_BYTES = 256 * 1024
    private const val FILE_NAME = "feature-diagnostics.json"
    private val storeLock = Any()

    enum class Feature { CAST, DISPLAY, CHARGING, NOTIFICATION, WALLPAPER, SCREENSHOT, RECORDING, MOD, UPDATE, PRIVILEGE }
    enum class CastMode { DIRECT, VIRTUAL, UNKNOWN }
    enum class Entry {
        PAGE, TILE, URI, NOTIFICATION_ACTION, BACKGROUND, WALLPAPER_STUDIO, WALLPAPER_SHORTCUT, MOD_INSTALLER, MOD_MANAGER,
        UPDATE_SCREEN, UPDATE_AUTOMATIC, UPDATE_MANUAL, PRIVILEGE_MANAGER,
    }
    enum class Stage {
        TRIGGERED, CONNECTING, AUTHORIZING, SERVICE_READY, CHECK, DOWNLOAD, CANDIDATE_FORMAT_VALIDATION,
        LIST, BACKUP, WRITE, READ_BACK, RESTORE, PREPARE, START, RENDER, STOP, ENCODE, SAVE, VERIFY, HANDOFF,
        SERVICE_DISCONNECTED, LISTENING, MOD_PACKAGE_VERIFY, MOD_AUTHORIZATION, MOD_INSTALL,
        MOD_START, MOD_RUNTIME, MOD_EXIT, MOD_UNINSTALL, CAPTURE, DECODE, SHELL_PREPARE, SHELL_COMPOSE,
        CONFIGURATION, APPLY, CONFIGURATION_READ_BACK, DISPLAY_CONDITION
    }
    enum class Outcome { COMPLETED, SKIPPED, REJECTED, PARTIAL, FAILED, UNCONFIRMED }
    enum class Reason {
        UNSUPPORTED_ARCHIVE, PERMISSION_DENIED, SERVICE_DISCONNECTED, CAPABILITY_UNAVAILABLE, OCCUPANCY_UNKNOWN,
        RESOURCE_BUSY, TIMEOUT, VALIDATION_FAILED, STORAGE_FAILED, PREVIEW_UNAVAILABLE,
        PREVIEW_READ_FAILED, PREVIEW_DECODE_FAILED, BACKUP_INCOMPLETE, RESTORE_CONFLICT,
        POLICY_DISABLED, CAPSULE_ROUTED, CHARGING_DISCONNECTED, DUPLICATE_TRIGGER, UNKNOWN,
        AUTHORIZATION_REQUIRED, BACKEND_UNAVAILABLE, BIND_FAILED, ENCODER_FAILED,
        DISPLAY_UNSUPPORTED, DISPLAY_CONDITION_UNMET, CONFIGURATION_SAVED_ONLY,
        CONFIGURATION_REJECTED, READ_BACK_MISMATCH,
        NOTIFICATION_CALLBACK, NOTIFICATION_ONGOING, NOTIFICATION_SELF,
        NOTIFICATION_NOT_SELECTED, NOTIFICATION_DND, NOTIFICATION_NOT_COVERED,
        NOTIFICATION_AUTOGROUP, NOTIFICATION_DISPLAY_FAILED, NOTIFICATION_PROCESSING_FAILED,
        CAPTURE_FAILED, DECODE_FAILED, SHELL_FAILED,
        MOD_SIGNATURE_INVALID, MOD_PACKAGE_REJECTED, MOD_AUTHOR_CHANGED, MOD_PERMISSION_REJECTED,
        MOD_RUNTIME_SCRIPT_ERROR, MOD_RUNTIME_LIMIT, MOD_RUNTIME_DISCONNECTED, MOD_RUNTIME_FAILURE,
        MOD_UNINSTALL_BLOCKED, MOD_UNINSTALL_FAILED, WALLPAPER_OTHER_THEME_ACTIVE, WALLPAPER_LEGACY_OWNER_ACTIVE
    }
    enum class Evidence {
        SOURCE_NOT_WRITTEN, BACKUP_CONFIRMED, WRITE_CONFIRMED, READ_BACK_CONFIRMED,
        CONTENT_DRAW_TRAVERSAL_OBSERVED, CAPTURE_CONFIRMED, DECODE_CONFIRMED,
        ORIGINAL_SAVED, COMPOSITE_SAVED, CONFIGURATION_SAVED,
        CONFIGURATION_APPLIED, CONFIGURATION_READ_BACK_OBSERVED,
        TASK_RETURN_CONFIRMED, LAUNCHER_RESTORE_CONFIRMED
    }
    enum class PrivilegeBackend { SHIZUKU, ROOT }

    data class Record @JvmOverloads constructor(
        val operationId: String,
        val timestampMs: Long,
        val feature: Feature,
        val entry: Entry,
        val stage: Stage,
        val outcome: Outcome,
        val reason: Reason,
        val evidence: Set<Evidence>,
        val appVersion: String = BuildConfig.VERSION_NAME,
        val selectedBackend: PrivilegeBackend? = null,
        val actualBackend: PrivilegeBackend? = null,
        val selectedCastMode: CastMode? = null,
        val actualCastMode: CastMode? = null,
    ) {
        fun toJson() = JSONObject()
            .put("operationId", operationId)
            .put("timestampMs", timestampMs)
            .put("appVersion", appVersion)
            .put("feature", feature.name.lowercase())
            .put("entry", entry.name.lowercase())
            .put("stage", stage.name.lowercase())
            .put("outcome", outcome.name.lowercase())
            .put("reason", reason.name.lowercase())
            .put("reasonCategory", reasonCategory(reason))
            .apply { selectedBackend?.let { put("selectedBackend", it.name.lowercase()) } }
            .apply { actualBackend?.let { put("actualBackend", it.name.lowercase()) } }
            .apply { selectedCastMode?.let { put("selectedCastMode", it.name.lowercase()) } }
            .apply { actualCastMode?.let { put("actualCastMode", it.name.lowercase()) } }
            .put("evidence", JSONArray().apply { evidence.sortedBy { it.name }.forEach { put(it.name.lowercase()) } })
    }

    /** Repeated routine events can share a typed feature/reason/entry time bucket. */
    data class AggregateRecord(
        val feature: Feature,
        val entry: Entry,
        val reason: Reason,
        val bucketStartMs: Long,
        val windowStartMs: Long,
        val windowEndMs: Long,
        val count: Int,
        val appVersion: String = BuildConfig.VERSION_NAME,
    ) {
        fun toJson() = JSONObject()
            .put("feature", feature.name.lowercase())
            .put("entry", entry.name.lowercase())
            .put("reason", reason.name.lowercase())
            .put("reasonCategory", reasonCategory(reason))
            .put("bucketStartMs", bucketStartMs)
            .put("windowStartMs", windowStartMs)
            .put("windowEndMs", windowEndMs)
            .put("count", count)
            .put("appVersion", appVersion)
    }

    /** The exact typed pre-write rejection drives both the safe hint and its stored evidence. */
    fun recordWallpaperFormatRejected(
        context: Context,
        operationId: String = UUID.randomUUID().toString(),
        failure: Throwable,
    ): Boolean {
        if (unsupportedWallpaperFormat(failure) == null) return false
        if (!validOperationId(operationId)) return true
        record(context, Record(operationId, System.currentTimeMillis(), Feature.WALLPAPER,
            Entry.WALLPAPER_STUDIO, Stage.CANDIDATE_FORMAT_VALIDATION, Outcome.REJECTED,
            Reason.UNSUPPORTED_ARCHIVE, setOf(Evidence.SOURCE_NOT_WRITTEN)))
        return true
    }

    fun unsupportedWallpaperFormat(failure: Throwable): AiRearWallpaperArchive.UnsupportedFormat? =
        generateSequence(failure as Throwable?) { it.cause }
            .take(8)
            .filterIsInstance<AiRearWallpaperArchive.UnsupportedFormat>()
            .firstOrNull()

    fun wallpaperBackupIncomplete(failure: Throwable): Boolean =
        generateSequence(failure as Throwable?) { it.cause }
            .take(8).any { it is AiRearWallpaperJournal.BackupIncompleteException }

    fun wallpaperPrewriteRejectedRecord(
        operationId: String,
        reason: Reason,
        timestampMs: Long = System.currentTimeMillis(),
    ) = Record(operationId, timestampMs, Feature.WALLPAPER, Entry.WALLPAPER_STUDIO,
        Stage.CHECK, Outcome.REJECTED, reason, setOf(Evidence.SOURCE_NOT_WRITTEN))

    fun wallpaperPrewriteReason(failure: Throwable): Reason? = when {
        failure is SecurityException -> Reason.PERMISSION_DENIED
        failure !is IllegalStateException -> null
        failure.message == "WALLPAPER_LEGACY_BACKUP_INVALID" -> Reason.BACKUP_INCOMPLETE
        failure.message == "WALLPAPER_LEGACY_UNVERIFIED" ||
            failure.message == "WALLPAPER_ADOPTION_CHANGED" -> Reason.VALIDATION_FAILED
        else -> null
    }

    /** Records only the journal's typed result and explicit store replies, never exception text. */
    fun recordWallpaperTransaction(
        context: Context,
        operationId: String,
        entry: Entry,
        restoring: Boolean,
        connection: AiRearWallpaperConnection,
        succeeded: Boolean,
        readBackConfirmed: Boolean,
        unsupportedArchive: Boolean = false,
        backupIncomplete: Boolean = false,
        prewriteRejectionReason: Reason? = null,
    ) {
        val stage: Stage
        val outcome: Outcome
        val reason: Reason
        when {
            prewriteRejectionReason != null -> {
                stage = Stage.CHECK
                outcome = Outcome.REJECTED
                reason = prewriteRejectionReason
            }
            unsupportedArchive -> {
                stage = Stage.CANDIDATE_FORMAT_VALIDATION
                outcome = Outcome.REJECTED
                reason = Reason.UNSUPPORTED_ARCHIVE
            }
            connection.writePermissionDenied -> {
                stage = if (restoring) Stage.RESTORE else Stage.WRITE
                outcome = Outcome.REJECTED
                reason = Reason.PERMISSION_DENIED
            }
            backupIncomplete -> {
                stage = Stage.BACKUP
                outcome = Outcome.FAILED
                reason = Reason.BACKUP_INCOMPLETE
            }
            connection.restoreConflict -> {
                stage = Stage.RESTORE
                outcome = Outcome.REJECTED
                reason = Reason.RESTORE_CONFLICT
            }
            connection.adoptionRejected -> {
                stage = Stage.WRITE
                outcome = Outcome.REJECTED
                reason = connection.adoptionRejectionReason
            }
            succeeded && readBackConfirmed -> {
                stage = if (restoring) Stage.RESTORE else Stage.READ_BACK
                outcome = Outcome.COMPLETED
                reason = Reason.UNKNOWN
            }
            readBackConfirmed -> {
                stage = if (restoring) Stage.RESTORE else Stage.READ_BACK
                outcome = Outcome.PARTIAL
                reason = Reason.UNKNOWN
            }
            connection.writeRequested -> {
                stage = if (restoring) Stage.RESTORE else if (connection.writeConfirmed) Stage.READ_BACK else Stage.WRITE
                outcome = Outcome.UNCONFIRMED
                reason = Reason.UNKNOWN
            }
            else -> {
                stage = if (restoring) Stage.RESTORE else Stage.BACKUP
                outcome = Outcome.FAILED
                reason = Reason.UNKNOWN
            }
        }
        val evidence = buildSet {
            if (connection.backupConfirmed || (restoring && readBackConfirmed)) add(Evidence.BACKUP_CONFIRMED)
            if (connection.writeConfirmed) add(Evidence.WRITE_CONFIRMED)
            if (readBackConfirmed) add(Evidence.READ_BACK_CONFIRMED)
            if (unsupportedArchive || connection.writePermissionDenied || connection.adoptionRejected
                || (!restoring && !connection.writeRequested))
                add(Evidence.SOURCE_NOT_WRITTEN)
        }
        record(context, Record(operationId, System.currentTimeMillis(), Feature.WALLPAPER,
            entry, stage, outcome, reason, evidence))
    }


    @JvmStatic
    fun recordPrivilegeConnection(
        context: Context,
        operationId: String,
        stage: Stage,
        outcome: Outcome,
        reason: Reason,
        selectedBackend: PrivilegeBackend,
        actualBackend: PrivilegeBackend? = null,
    ) {
        record(context, Record(operationId, System.currentTimeMillis(), Feature.PRIVILEGE,
            Entry.PRIVILEGE_MANAGER, stage, outcome, reason, emptySet(),
            selectedBackend = selectedBackend, actualBackend = actualBackend))
    }

    /** A repeated stage for one operation replaces the prior state and accumulates confirmed evidence. */
    fun record(context: Context, record: Record) {
        if (!validOperationId(record.operationId) || !validVersion(record.appVersion)) return
        synchronized(storeLock) { runCatching {
            val file = File(context.noBackupFilesDir, FILE_NAME)
            val now = System.currentTimeMillis()
            if (!inWindow(record.timestampMs, now)) return
            val existing = read(file)
            val keptRecords = existing.records.filter { inWindow(it.timestampMs, now) }.toMutableList()
            val keptAggregates = existing.aggregates.filter { it.windowStartMs >= now - WINDOW_MS }
            val expired = existing.records.size - keptRecords.size + existing.aggregates.size - keptAggregates.size
            val priorIndex = keptRecords.indexOfFirst { it.operationId == record.operationId }
            if (priorIndex < 0) {
                keptRecords += record
            } else {
                val prior = keptRecords[priorIndex]
                if (prior.feature != record.feature || prior.entry != record.entry || prior.appVersion != record.appVersion) return
                keptRecords[priorIndex] = record.copy(evidence = prior.evidence + record.evidence,
                    selectedBackend = record.selectedBackend ?: prior.selectedBackend,
                    actualBackend = record.actualBackend ?: prior.actualBackend,
                    selectedCastMode = record.selectedCastMode ?: prior.selectedCastMode,
                    actualCastMode = record.actualCastMode ?: prior.actualCastMode)
            }
            write(file, Ledger(keptRecords, keptAggregates, existing.evicted + expired))
        } }
    }

    /** Aggregate by a fixed 15-minute bucket, never by caller-supplied text or identifier. */
    fun aggregate(context: Context, feature: Feature, entry: Entry, reason: Reason, timestampMs: Long = System.currentTimeMillis()) =
        aggregate(context, feature, entry, reason, timestampMs, 1)

    /** Add a bounded anonymous callback count in one ledger write. */
    fun aggregate(context: Context, feature: Feature, entry: Entry, reason: Reason, timestampMs: Long, increment: Int) =
        aggregate(context, feature, entry, reason, timestampMs, timestampMs, increment)

    /** Preserve the observed interval while writing a buffered count into its actual 15-minute bucket. */
    fun aggregate(
        context: Context,
        feature: Feature,
        entry: Entry,
        reason: Reason,
        windowStartMs: Long,
        windowEndMs: Long,
        increment: Int,
    ) {
        if (increment <= 0 || windowStartMs > windowEndMs) return
        synchronized(storeLock) { runCatching {
            val now = System.currentTimeMillis()
            if (!inWindow(windowStartMs, now) || !inWindow(windowEndMs, now)) return
            val file = File(context.noBackupFilesDir, FILE_NAME)
            val existing = read(file)
            val keptRecords = existing.records.filter { inWindow(it.timestampMs, now) }
            val keptAggregates = existing.aggregates.filter { it.windowStartMs >= now - WINDOW_MS }.toMutableList()
            val expired = existing.records.size - keptRecords.size + existing.aggregates.size - keptAggregates.size
            val bucket = windowStartMs / AGGREGATE_WINDOW_MS * AGGREGATE_WINDOW_MS
            if (windowEndMs / AGGREGATE_WINDOW_MS * AGGREGATE_WINDOW_MS != bucket) return
            val index = keptAggregates.indexOfFirst {
                it.feature == feature && it.entry == entry && it.reason == reason &&
                    it.bucketStartMs == bucket && it.appVersion == BuildConfig.VERSION_NAME
            }
            if (index < 0) keptAggregates += AggregateRecord(feature, entry, reason, bucket,
                windowStartMs, windowEndMs, increment)
            else keptAggregates[index] = keptAggregates[index].let {
                it.copy(windowStartMs = minOf(it.windowStartMs, windowStartMs),
                    windowEndMs = maxOf(it.windowEndMs, windowEndMs),
                    count = (it.count.toLong() + increment).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            write(file, Ledger(keptRecords, keptAggregates, existing.evicted + expired))
        } }
    }

    @JvmOverloads
    @JvmStatic
    fun report(context: Context, nowMs: Long = System.currentTimeMillis()): JSONObject {
        val ledger = synchronized(storeLock) {
            runCatching { read(File(context.noBackupFilesDir, FILE_NAME)) }
                .getOrElse { Ledger(storageUnavailable = true) }
        }
        val retainedRecords = ledger.records.filter { it.timestampMs >= nowMs - WINDOW_MS }
        val retainedAggregates = ledger.aggregates.filter { it.windowStartMs >= nowMs - WINDOW_MS }
        val expired = ledger.records.size - retainedRecords.size + ledger.aggregates.size - retainedAggregates.size
        val kept = trim(retainedRecords, retainedAggregates)
        val observedFeatures = retainedRecords.mapTo(mutableSetOf()) { it.feature }
        retainedAggregates.mapTo(observedFeatures) { it.feature }
        val unobservedFeatures = JSONArray().apply {
            Feature.values().filterNot { it in observedFeatures }.forEach { put(it.name.lowercase()) }
        }
        val gaps = JSONArray()
        if (ledger.evicted > 0 || expired > 0 || kept.trimmed > 0) gaps.put("older_or_over_capacity_records_trimmed")
        if (ledger.storageUnavailable) gaps.put("local_record_store_unavailable")
        val starts = kept.records.map { it.timestampMs } + kept.aggregates.map { it.windowStartMs }
        val ends = kept.records.map { it.timestampMs } + kept.aggregates.map { it.windowEndMs }
        return JSONObject()
            .put("schemaVersion", 1)
            .put("windowHours", 72)
            .put("coverageStartMs", starts.minOrNull() ?: JSONObject.NULL)
            .put("coverageEndMs", ends.maxOrNull() ?: JSONObject.NULL)
            .put("unobservedFeatures", unobservedFeatures)
            .put("knownGaps", gaps)
            .put("recordsTrimmed", ledger.evicted + expired + kept.trimmed)
            .put("records", reportRecords(kept.records))
            .put("aggregates", JSONArray().apply { kept.aggregates.forEach { put(it.toJson()) } })
    }

    /** Produces the same typed failure payload embedded in the user's shared report. */
    internal fun reportRecords(records: List<Record>): JSONArray = JSONArray().apply {
        records.forEach { put(it.toJson()) }
    }

    /** Stable, content-free reason class used by diagnostics export and coverage contracts. */
    internal fun reasonCategory(reason: Reason): String = when (reason) {
        Reason.UNSUPPORTED_ARCHIVE -> "archive"
        Reason.PERMISSION_DENIED, Reason.AUTHORIZATION_REQUIRED, Reason.MOD_PERMISSION_REJECTED -> "permission"
        Reason.SERVICE_DISCONNECTED, Reason.BIND_FAILED, Reason.BACKEND_UNAVAILABLE,
        Reason.MOD_RUNTIME_DISCONNECTED -> "service"
        Reason.CAPABILITY_UNAVAILABLE, Reason.OCCUPANCY_UNKNOWN, Reason.POLICY_DISABLED,
        Reason.CAPSULE_ROUTED -> "capability"
        Reason.RESOURCE_BUSY, Reason.CHARGING_DISCONNECTED, Reason.DUPLICATE_TRIGGER -> "resource"
        Reason.TIMEOUT -> "timeout"
        Reason.VALIDATION_FAILED, Reason.MOD_SIGNATURE_INVALID, Reason.MOD_PACKAGE_REJECTED,
        Reason.MOD_AUTHOR_CHANGED -> "validation"
        Reason.STORAGE_FAILED, Reason.BACKUP_INCOMPLETE, Reason.RESTORE_CONFLICT,
        Reason.CONFIGURATION_SAVED_ONLY -> "storage"
        Reason.PREVIEW_UNAVAILABLE, Reason.PREVIEW_READ_FAILED, Reason.PREVIEW_DECODE_FAILED -> "preview"
        Reason.UNKNOWN -> "unknown"
        Reason.ENCODER_FAILED -> "encoding"
        Reason.DISPLAY_UNSUPPORTED, Reason.DISPLAY_CONDITION_UNMET -> "display"
        Reason.CONFIGURATION_REJECTED, Reason.READ_BACK_MISMATCH -> "configuration"
        Reason.NOTIFICATION_CALLBACK, Reason.NOTIFICATION_ONGOING, Reason.NOTIFICATION_SELF,
        Reason.NOTIFICATION_NOT_SELECTED, Reason.NOTIFICATION_DND, Reason.NOTIFICATION_NOT_COVERED,
        Reason.NOTIFICATION_AUTOGROUP, Reason.NOTIFICATION_DISPLAY_FAILED,
        Reason.NOTIFICATION_PROCESSING_FAILED -> "notification"
        Reason.CAPTURE_FAILED -> "capture"
        Reason.DECODE_FAILED -> "decoding"
        Reason.SHELL_FAILED -> "shell"
        Reason.MOD_RUNTIME_SCRIPT_ERROR, Reason.MOD_RUNTIME_LIMIT, Reason.MOD_RUNTIME_FAILURE -> "mod_runtime"
        Reason.MOD_UNINSTALL_BLOCKED, Reason.MOD_UNINSTALL_FAILED -> "mod_uninstall"
        Reason.WALLPAPER_OTHER_THEME_ACTIVE, Reason.WALLPAPER_LEGACY_OWNER_ACTIVE -> "wallpaper"
    }

    /** A locked-notification host that fails its final admission gate never became visible. */
    @JvmStatic
    fun notificationAdmissionRejectedRecord(
        operationId: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) = Record(
        operationId = operationId,
        timestampMs = timestampMs,
        feature = Feature.NOTIFICATION,
        entry = Entry.NOTIFICATION_ACTION,
        stage = Stage.RENDER,
        outcome = Outcome.REJECTED,
        reason = Reason.NOTIFICATION_DISPLAY_FAILED,
        evidence = emptySet(),
    )

    /** Records a typed, content-free rejection from notification replacement admission. */
    @JvmStatic
    fun notificationReplacementRejectedRecord(
        operationId: String,
        reason: Reason,
        timestampMs: Long = System.currentTimeMillis(),
    ) = Record(
        operationId = operationId,
        timestampMs = timestampMs,
        feature = Feature.NOTIFICATION,
        entry = Entry.NOTIFICATION_ACTION,
        stage = Stage.RENDER,
        outcome = Outcome.REJECTED,
        reason = reason,
        evidence = emptySet(),
    )

    private data class Ledger(
        val records: List<Record> = emptyList(),
        val aggregates: List<AggregateRecord> = emptyList(),
        val evicted: Int = 0,
        val storageUnavailable: Boolean = false,
    )

    private data class Retained(
        val records: List<Record>,
        val aggregates: List<AggregateRecord>,
        val trimmed: Int,
    )

    private fun trim(records: List<Record>, aggregates: List<AggregateRecord>): Retained {
        val keptRecords = mutableListOf<Record>()
        val keptAggregates = mutableListOf<AggregateRecord>()
        // Reserve space for the ledger/report envelope so stored and exported event sections stay bounded.
        var bytes = 512
        val orderedRecords = records.sortedWith(compareBy<Record> { priority(it) }.thenByDescending { it.timestampMs })
        fun retain(record: Record) {
            val size = jsonSize(record.toJson(), keptRecords.isNotEmpty() || keptAggregates.isNotEmpty())
            if (bytes + size <= MAX_BYTES) {
                keptRecords += record
                bytes += size
            }
        }
        orderedRecords.filter { priority(it) == 0 }.forEach(::retain)
        for (aggregate in aggregates.sortedByDescending { it.windowEndMs }) {
            val size = jsonSize(aggregate.toJson(), keptRecords.isNotEmpty() || keptAggregates.isNotEmpty())
            if (bytes + size <= MAX_BYTES) {
                keptAggregates += aggregate
                bytes += size
            }
        }
        orderedRecords.filter { priority(it) != 0 }.forEach(::retain)
        return Retained(keptRecords.sortedBy { it.timestampMs }, keptAggregates.sortedBy { it.windowStartMs },
            records.size + aggregates.size - keptRecords.size - keptAggregates.size)
    }

    private fun jsonSize(value: JSONObject, hasPrior: Boolean) =
        value.toString().toByteArray(Charsets.UTF_8).size + if (hasPrior) 1 else 0

    private fun priority(record: Record) = when (record.outcome) {
        Outcome.FAILED, Outcome.PARTIAL, Outcome.UNCONFIRMED, Outcome.REJECTED -> 0
        Outcome.COMPLETED, Outcome.SKIPPED -> 1
    }

    private fun read(file: File): Ledger {
        if (!file.isFile) return Ledger()
        if (file.length() > MAX_BYTES) throw IllegalStateException("Feature diagnostic record store exceeds limit")
        val root = JSONObject(file.readText(Charsets.UTF_8))
        if (root.optInt("schemaVersion") != 1) return Ledger()
        val records = mutableListOf<Record>()
        val recordArray = root.optJSONArray("records") ?: JSONArray()
        for (index in 0 until recordArray.length()) {
            runCatching {
                val value = recordArray.getJSONObject(index)
                val version = value.getString("appVersion")
                if (!validVersion(version)) return@runCatching
                val evidence = value.getJSONArray("evidence")
                records += Record(value.getString("operationId"), value.getLong("timestampMs"),
                    Feature.valueOf(value.getString("feature").uppercase()),
                    Entry.valueOf(value.getString("entry").uppercase()), Stage.valueOf(value.getString("stage").uppercase()),
                    Outcome.valueOf(value.getString("outcome").uppercase()), Reason.valueOf(value.getString("reason").uppercase()),
                    buildSet {
                        for (evidenceIndex in 0 until evidence.length())
                            add(Evidence.valueOf(evidence.getString(evidenceIndex).uppercase()))
                    }, version,
                    value.optString("selectedBackend").takeIf { it.isNotEmpty() && it != "null" }
                        ?.let { PrivilegeBackend.valueOf(it.uppercase()) },
                    value.optString("actualBackend").takeIf { it.isNotEmpty() && it != "null" }
                        ?.let { PrivilegeBackend.valueOf(it.uppercase()) },
                    value.optString("selectedCastMode").takeIf { it.isNotEmpty() && it != "null" }
                        ?.let { CastMode.valueOf(it.uppercase()) },
                    value.optString("actualCastMode").takeIf { it.isNotEmpty() && it != "null" }
                        ?.let { CastMode.valueOf(it.uppercase()) })
            }
        }
        val aggregates = mutableListOf<AggregateRecord>()
        val aggregateArray = root.optJSONArray("aggregates") ?: JSONArray()
        for (index in 0 until aggregateArray.length()) {
            runCatching {
                val value = aggregateArray.getJSONObject(index)
                val version = value.getString("appVersion")
                val count = value.getInt("count")
                if (!validVersion(version) || count < 1) return@runCatching
                aggregates += AggregateRecord(Feature.valueOf(value.getString("feature").uppercase()),
                    Entry.valueOf(value.getString("entry").uppercase()), Reason.valueOf(value.getString("reason").uppercase()),
                    value.getLong("bucketStartMs"), value.getLong("windowStartMs"),
                    value.getLong("windowEndMs"), count, version)
            }
        }
        return Ledger(records, aggregates, root.optInt("recordsTrimmed").coerceAtLeast(0))
    }

    private fun write(file: File, ledger: Ledger) {
        val retained = trim(ledger.records, ledger.aggregates)
        val root = JSONObject().put("schemaVersion", 1)
            .put("recordsTrimmed", ledger.evicted + retained.trimmed)
            .put("records", JSONArray().apply { retained.records.forEach { put(it.toJson()) } })
            .put("aggregates", JSONArray().apply { retained.aggregates.forEach { put(it.toJson()) } })
        val temp = File(file.parentFile, "$FILE_NAME.tmp")
        temp.writeText(root.toString(), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IllegalStateException("Could not persist feature diagnostics")
        }
    }

    private fun inWindow(timestampMs: Long, nowMs: Long) =
        timestampMs >= nowMs - WINDOW_MS && timestampMs <= nowMs + 5 * 60 * 1000

    private fun validOperationId(value: String) =
        value.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))

    private fun validVersion(value: String) = value.matches(Regex("[A-Za-z0-9][A-Za-z0-9.+_-]{0,79}"))
}
