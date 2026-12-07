package top.zainzh.rearscreen

import android.content.Context
import android.content.ContextWrapper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FailureDiagnosticsContractTest {
    @Test
    fun everyDiagnosticEnumHasAStableUniqueSnakeCaseToken() {
        assertTokens(FailureDiagnostics.Feature.values().map { it.name }, listOf(
            "CAST", "DISPLAY", "CHARGING", "NOTIFICATION", "WALLPAPER", "SCREENSHOT", "RECORDING", "MOD", "UPDATE", "PRIVILEGE"))
        assertTokens(FailureDiagnostics.CastMode.values().map { it.name }, listOf("DIRECT", "VIRTUAL", "UNKNOWN"))
        assertTokens(FailureDiagnostics.Entry.values().map { it.name }, listOf(
            "PAGE", "TILE", "URI", "NOTIFICATION_ACTION", "BACKGROUND", "WALLPAPER_STUDIO", "WALLPAPER_SHORTCUT",
            "MOD_INSTALLER", "MOD_MANAGER", "UPDATE_SCREEN", "UPDATE_AUTOMATIC", "UPDATE_MANUAL", "PRIVILEGE_MANAGER"))
        assertTokens(FailureDiagnostics.Stage.values().map { it.name }, listOf(
            "TRIGGERED", "CONNECTING", "AUTHORIZING", "SERVICE_READY", "CHECK", "DOWNLOAD", "CANDIDATE_FORMAT_VALIDATION",
            "LIST", "BACKUP", "WRITE", "READ_BACK", "RESTORE", "PREPARE", "START", "RENDER", "STOP", "ENCODE", "SAVE",
            "VERIFY", "HANDOFF", "SERVICE_DISCONNECTED", "LISTENING", "MOD_PACKAGE_VERIFY", "MOD_AUTHORIZATION", "MOD_INSTALL",
            "MOD_START", "MOD_RUNTIME", "MOD_EXIT", "MOD_UNINSTALL", "CAPTURE", "DECODE", "SHELL_PREPARE", "SHELL_COMPOSE",
            "CONFIGURATION", "APPLY", "CONFIGURATION_READ_BACK", "DISPLAY_CONDITION"))
        assertTokens(FailureDiagnostics.Outcome.values().map { it.name }, listOf("COMPLETED", "SKIPPED", "REJECTED", "PARTIAL", "FAILED", "UNCONFIRMED"))
        assertTokens(FailureDiagnostics.Reason.values().map { it.name }, listOf(
            "UNSUPPORTED_ARCHIVE", "PERMISSION_DENIED", "SERVICE_DISCONNECTED", "CAPABILITY_UNAVAILABLE", "OCCUPANCY_UNKNOWN",
            "RESOURCE_BUSY", "TIMEOUT", "VALIDATION_FAILED", "STORAGE_FAILED", "PREVIEW_UNAVAILABLE", "PREVIEW_READ_FAILED",
            "PREVIEW_DECODE_FAILED", "BACKUP_INCOMPLETE", "RESTORE_CONFLICT", "POLICY_DISABLED", "CAPSULE_ROUTED",
            "CHARGING_DISCONNECTED", "DUPLICATE_TRIGGER", "UNKNOWN", "AUTHORIZATION_REQUIRED", "BACKEND_UNAVAILABLE", "BIND_FAILED",
            "ENCODER_FAILED", "DISPLAY_UNSUPPORTED", "DISPLAY_CONDITION_UNMET", "CONFIGURATION_SAVED_ONLY", "CONFIGURATION_REJECTED",
            "READ_BACK_MISMATCH", "NOTIFICATION_CALLBACK", "NOTIFICATION_ONGOING", "NOTIFICATION_SELF", "NOTIFICATION_NOT_SELECTED",
            "NOTIFICATION_DND", "NOTIFICATION_NOT_COVERED", "NOTIFICATION_AUTOGROUP", "NOTIFICATION_DISPLAY_FAILED",
            "NOTIFICATION_PROCESSING_FAILED", "CAPTURE_FAILED", "DECODE_FAILED", "SHELL_FAILED", "MOD_SIGNATURE_INVALID",
            "MOD_PACKAGE_REJECTED", "MOD_AUTHOR_CHANGED", "MOD_PERMISSION_REJECTED", "MOD_RUNTIME_SCRIPT_ERROR", "MOD_RUNTIME_LIMIT",
            "MOD_RUNTIME_DISCONNECTED", "MOD_RUNTIME_FAILURE", "MOD_UNINSTALL_BLOCKED", "MOD_UNINSTALL_FAILED",
            "WALLPAPER_OTHER_THEME_ACTIVE", "WALLPAPER_LEGACY_OWNER_ACTIVE"))
        assertTokens(FailureDiagnostics.Evidence.values().map { it.name }, listOf(
            "SOURCE_NOT_WRITTEN", "BACKUP_CONFIRMED", "WRITE_CONFIRMED", "READ_BACK_CONFIRMED", "CONTENT_DRAW_TRAVERSAL_OBSERVED",
            "CAPTURE_CONFIRMED", "DECODE_CONFIRMED", "ORIGINAL_SAVED", "COMPOSITE_SAVED", "CONFIGURATION_SAVED",
            "CONFIGURATION_APPLIED", "CONFIGURATION_READ_BACK_OBSERVED", "TASK_RETURN_CONFIRMED", "LAUNCHER_RESTORE_CONFIRMED"))
        assertTokens(FailureDiagnostics.PrivilegeBackend.values().map { it.name }, listOf("SHIZUKU", "ROOT"))
    }

    @Test
    fun reasonClassificationIsCompleteAndNonEmpty() {
        val reasons = FailureDiagnostics.Reason.values().toList()
        val categories = reasons.associateWith(FailureDiagnostics::reasonCategory)
        assertEquals("reason classifications must enumerate every current reason", reasons.toSet(), categories.keys)
        categories.forEach { (reason, category) -> assertTrue("$reason has no export category", category.isNotBlank()) }
        assertEquals(expectedReasonCategories(), categories)
    }

    @Test
    fun recordAndAggregateJsonKeepTheirStableExportShape() {
        val record = FailureDiagnostics.Record("12345678-1234-1234-1234-123456789abc", 1_800_000_000_000,
            FailureDiagnostics.Feature.CAST, FailureDiagnostics.Entry.PAGE, FailureDiagnostics.Stage.START,
            FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.TIMEOUT,
            setOf(FailureDiagnostics.Evidence.CAPTURE_CONFIRMED), "4.0.1",
            FailureDiagnostics.PrivilegeBackend.ROOT, FailureDiagnostics.PrivilegeBackend.SHIZUKU,
            FailureDiagnostics.CastMode.DIRECT, FailureDiagnostics.CastMode.VIRTUAL)
        val recordJson = record.toJson()
        assertEquals(setOf("operationId", "timestampMs", "appVersion", "feature", "entry", "stage", "outcome", "reason",
            "reasonCategory", "selectedBackend", "actualBackend", "selectedCastMode", "actualCastMode", "evidence"), keys(recordJson))
        assertEquals("capture_confirmed", recordJson.getJSONArray("evidence").getString(0))

        val aggregateJson = FailureDiagnostics.AggregateRecord(FailureDiagnostics.Feature.CAST, FailureDiagnostics.Entry.PAGE,
            FailureDiagnostics.Reason.TIMEOUT, 1_800_000_000_000, 1_800_000_000_001, 1_800_000_000_002, 3, "4.0.1").toJson()
        assertEquals(setOf("feature", "entry", "reason", "reasonCategory", "bucketStartMs", "windowStartMs", "windowEndMs", "count", "appVersion"),
            keys(aggregateJson))
    }

    @Test
    fun everyEnumValueSurvivesTheActualExportProjection() {
        FailureDiagnostics.Feature.values().forEach { value ->
            val record = sampleRecord().copy(feature = value)
            assertEquals(value.name.lowercase(), FailureDiagnostics.reportRecords(listOf(record)).getJSONObject(0).getString("feature"))
        }
        FailureDiagnostics.Entry.values().forEach { value ->
            assertEquals(value.name.lowercase(), FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(entry = value))).getJSONObject(0).getString("entry"))
        }
        FailureDiagnostics.Stage.values().forEach { value ->
            assertEquals(value.name.lowercase(), FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(stage = value))).getJSONObject(0).getString("stage"))
        }
        FailureDiagnostics.Outcome.values().forEach { value ->
            assertEquals(value.name.lowercase(), FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(outcome = value))).getJSONObject(0).getString("outcome"))
        }
        FailureDiagnostics.Reason.values().forEach { value ->
            val record = FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(reason = value))).getJSONObject(0)
            assertEquals(value.name.lowercase(), record.getString("reason"))
            assertEquals(FailureDiagnostics.reasonCategory(value), record.getString("reasonCategory"))
        }
        FailureDiagnostics.Evidence.values().forEach { value ->
            val record = FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(evidence = setOf(value)))).getJSONObject(0)
            assertEquals(value.name.lowercase(), record.getJSONArray("evidence").getString(0))
        }
        FailureDiagnostics.CastMode.values().forEach { value ->
            val record = FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(selectedCastMode = value))).getJSONObject(0)
            assertEquals(value.name.lowercase(), record.getString("selectedCastMode"))
        }
        FailureDiagnostics.PrivilegeBackend.values().forEach { value ->
            val record = FailureDiagnostics.reportRecords(listOf(sampleRecord().copy(selectedBackend = value))).getJSONObject(0)
            assertEquals(value.name.lowercase(), record.getString("selectedBackend"))
        }
    }

    @Test
    fun persistenceAndReadbackPreserveTypedRecordsAndAggregates() {
        val directory = Files.createTempDirectory("failure-diagnostics-contract").toFile()
        try {
            val context = object : ContextWrapper(null) {
                override fun getNoBackupFilesDir(): File = directory
            }
            val record = sampleRecord()
            FailureDiagnostics.record(context, record)
            FailureDiagnostics.aggregate(context, record.feature, record.entry, record.reason,
                record.timestampMs, record.timestampMs, 2)

            val report = FailureDiagnostics.report(context, record.timestampMs)
            val storedRecord = report.getJSONArray("records").getJSONObject(0)
            assertEquals(record.toJson().toString(), storedRecord.toString())
            val aggregate = report.getJSONArray("aggregates").getJSONObject(0)
            assertEquals("cast", aggregate.getString("feature"))
            assertEquals("page", aggregate.getString("entry"))
            assertEquals("timeout", aggregate.getString("reason"))
            assertEquals("timeout", aggregate.getString("reasonCategory"))
            assertEquals(2, aggregate.getInt("count"))
            assertNotNull(JSONObject(report.toString()).optJSONArray("knownGaps"))
            assertFalse(report.getJSONArray("unobservedFeatures").toString().contains("cast"))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun sampleRecord() = FailureDiagnostics.Record(
        "12345678-1234-1234-1234-123456789abc", System.currentTimeMillis(), FailureDiagnostics.Feature.CAST,
        FailureDiagnostics.Entry.PAGE, FailureDiagnostics.Stage.START, FailureDiagnostics.Outcome.FAILED,
        FailureDiagnostics.Reason.TIMEOUT, setOf(FailureDiagnostics.Evidence.CAPTURE_CONFIRMED), "4.0.1")

    private fun expectedReasonCategories(): Map<FailureDiagnostics.Reason, String> = buildMap {
        fun register(category: String, vararg reasons: FailureDiagnostics.Reason) {
            reasons.forEach { put(it, category) }
        }
        register("archive", FailureDiagnostics.Reason.UNSUPPORTED_ARCHIVE)
        register("permission", FailureDiagnostics.Reason.PERMISSION_DENIED, FailureDiagnostics.Reason.AUTHORIZATION_REQUIRED,
            FailureDiagnostics.Reason.MOD_PERMISSION_REJECTED)
        register("service", FailureDiagnostics.Reason.SERVICE_DISCONNECTED, FailureDiagnostics.Reason.BIND_FAILED,
            FailureDiagnostics.Reason.BACKEND_UNAVAILABLE, FailureDiagnostics.Reason.MOD_RUNTIME_DISCONNECTED)
        register("capability", FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE, FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN,
            FailureDiagnostics.Reason.POLICY_DISABLED, FailureDiagnostics.Reason.CAPSULE_ROUTED)
        register("resource", FailureDiagnostics.Reason.RESOURCE_BUSY, FailureDiagnostics.Reason.CHARGING_DISCONNECTED,
            FailureDiagnostics.Reason.DUPLICATE_TRIGGER)
        register("timeout", FailureDiagnostics.Reason.TIMEOUT)
        register("validation", FailureDiagnostics.Reason.VALIDATION_FAILED, FailureDiagnostics.Reason.MOD_SIGNATURE_INVALID,
            FailureDiagnostics.Reason.MOD_PACKAGE_REJECTED, FailureDiagnostics.Reason.MOD_AUTHOR_CHANGED)
        register("storage", FailureDiagnostics.Reason.STORAGE_FAILED, FailureDiagnostics.Reason.BACKUP_INCOMPLETE,
            FailureDiagnostics.Reason.RESTORE_CONFLICT, FailureDiagnostics.Reason.CONFIGURATION_SAVED_ONLY)
        register("preview", FailureDiagnostics.Reason.PREVIEW_UNAVAILABLE, FailureDiagnostics.Reason.PREVIEW_READ_FAILED,
            FailureDiagnostics.Reason.PREVIEW_DECODE_FAILED)
        register("unknown", FailureDiagnostics.Reason.UNKNOWN)
        register("encoding", FailureDiagnostics.Reason.ENCODER_FAILED)
        register("display", FailureDiagnostics.Reason.DISPLAY_UNSUPPORTED, FailureDiagnostics.Reason.DISPLAY_CONDITION_UNMET)
        register("configuration", FailureDiagnostics.Reason.CONFIGURATION_REJECTED, FailureDiagnostics.Reason.READ_BACK_MISMATCH)
        register("notification", FailureDiagnostics.Reason.NOTIFICATION_CALLBACK, FailureDiagnostics.Reason.NOTIFICATION_ONGOING,
            FailureDiagnostics.Reason.NOTIFICATION_SELF, FailureDiagnostics.Reason.NOTIFICATION_NOT_SELECTED,
            FailureDiagnostics.Reason.NOTIFICATION_DND, FailureDiagnostics.Reason.NOTIFICATION_NOT_COVERED,
            FailureDiagnostics.Reason.NOTIFICATION_AUTOGROUP, FailureDiagnostics.Reason.NOTIFICATION_DISPLAY_FAILED,
            FailureDiagnostics.Reason.NOTIFICATION_PROCESSING_FAILED)
        register("capture", FailureDiagnostics.Reason.CAPTURE_FAILED)
        register("decoding", FailureDiagnostics.Reason.DECODE_FAILED)
        register("shell", FailureDiagnostics.Reason.SHELL_FAILED)
        register("mod_runtime", FailureDiagnostics.Reason.MOD_RUNTIME_SCRIPT_ERROR,
            FailureDiagnostics.Reason.MOD_RUNTIME_LIMIT, FailureDiagnostics.Reason.MOD_RUNTIME_FAILURE)
        register("mod_uninstall", FailureDiagnostics.Reason.MOD_UNINSTALL_BLOCKED,
            FailureDiagnostics.Reason.MOD_UNINSTALL_FAILED)
        register("wallpaper", FailureDiagnostics.Reason.WALLPAPER_OTHER_THEME_ACTIVE,
            FailureDiagnostics.Reason.WALLPAPER_LEGACY_OWNER_ACTIVE)
    }

    private fun assertTokens(actualNames: List<String>, registeredNames: List<String>) {
        assertEquals("enum registration must be updated when a value is added", registeredNames.toSet(), actualNames.toSet())
        val tokens = actualNames.map { it.lowercase() }
        tokens.forEachIndexed { index, token ->
            assertTrue("$token must be non-empty lowercase snake_case", token.matches(Regex("[a-z]+(?:_[a-z]+)*")))
            assertTrue("$token must be unique", tokens.indexOf(token) == index)
        }
        assertEquals("registered export tokens must be one-to-one", actualNames.size, tokens.toSet().size)
    }

    private fun keys(value: JSONObject): Set<String> = buildSet {
        val iterator = value.keys()
        while (iterator.hasNext()) add(iterator.next())
    }
}
