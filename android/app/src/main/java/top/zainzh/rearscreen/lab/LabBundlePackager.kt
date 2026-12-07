package top.zainzh.rearscreen.lab

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LabBundlePackager {
    private data class PreparedEntry(
        val source: LabBundleEntry,
        val bytes: ByteArray,
        val counts: Map<String, Int>,
        val redacted: Boolean
    )

    fun preview(draft: LabBundleDraft): LabBundlePreview {
        val prepared = draft.entries.map(::prepare)
        val counts = sumCounts(prepared.filter { it.source.selected })
        return LabBundlePreview(
            prepared.map { item ->
                LabBundlePreviewEntry(
                    item.source.path, item.bytes.size, item.source.category, item.redacted,
                    item.source.optional, item.source.selected, item.bytes.toString(Charsets.UTF_8)
                        .takeIf { item.source.textPreview != null }, item.counts
                )
            }, draft.knownGaps, prepared.filter { it.source.selected }.sumOf { it.bytes.size.toLong() }, counts
        )
    }

    fun writeZip(draft: LabBundleDraft, selectedPaths: Set<String>, output: File): File {
        require(selectedPaths.all { path -> draft.entries.any { it.path == path } }) { "selectedPaths contains an unknown entry" }
        val selected = draft.entries.filter { it.path in selectedPaths }.sortedBy { it.optional }.map(::prepare)
        val included = ArrayList<PreparedEntry>()
        val dropped = ArrayList<String>()
        var contentBytes = 0L
        for (entry in selected) {
            val nextBytes = contentBytes + entry.bytes.size
            if (draft.sizeLimitBytes > 0 && nextBytes > draft.sizeLimitBytes) {
                dropped += entry.source.path
            } else {
                included += entry
                contentBytes = nextBytes
            }
        }
        val counts = sumCounts(included)
        val manifest = buildManifest(draft, included, counts, contentBytes, dropped)
        output.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(output)).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write((manifest.toString(2) + "\n").toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            included.forEach { entry ->
                zip.putNextEntry(ZipEntry(entry.source.path))
                zip.write(entry.bytes)
                zip.closeEntry()
            }
        }
        return output
    }

    private fun prepare(entry: LabBundleEntry): PreparedEntry {
        require(isSafePath(entry.path)) { "unsafe archive path: ${entry.path}" }
        val expectedCategory = when (entry.path.substringBefore('/')) {
            "snapshots" -> "snapshot"
            "logs" -> "log"
            "diagnostics" -> "diagnostics"
            "attachments" -> "attachment"
            else -> null
        }
        require(expectedCategory == entry.category) { "category does not match path: ${entry.path}" }
        val decoded = decodeUtf8(entry.content)
        if (decoded == null) return PreparedEntry(entry, entry.content, emptyMap(), false)
        val redacted = LabRedactor.redact(decoded)
        val counts = entry.redactionCounts.toMutableMap()
        redacted.countsByRule.forEach { (name, count) -> counts[name] = (counts[name] ?: 0) + count }
        return PreparedEntry(entry, redacted.text.toByteArray(Charsets.UTF_8), counts, true)
    }

    private fun buildManifest(
        draft: LabBundleDraft,
        files: List<PreparedEntry>,
        counts: Map<String, Int>,
        actualBytes: Long,
        dropped: List<String>
    ): JSONObject {
        val fileArray = JSONArray()
        files.forEach { file ->
            fileArray.put(JSONObject()
                .put("path", file.source.path)
                .put("sizeBytes", file.bytes.size)
                .put("sha256", sha256(file.bytes))
                .put("category", file.source.category)
                .put("redacted", file.redacted)
                .put("optionalIncluded", file.source.optional))
        }
        val redactionCounts = JSONObject()
        counts.toSortedMap().forEach { (name, count) -> redactionCounts.put(name, count) }
        val rules = JSONArray(REDACTION_RULE_NAMES)
        return JSONObject()
            .put("schemaVersion", 1)
            .put("captureSource", "L2_LAB_APK")
            .put("captureMode", draft.captureMode)
            .put("timeWindow", draft.timeWindow.toJson())
            .put("app", draft.app.toJson())
            .put("device", draft.device.toJson())
            .put("releaseIsolation", draft.releaseIsolation.toJson())
            .put("activeOverrides", JSONArray().apply { draft.activeOverrides.forEach { put(it.toJson()) } })
            .put("files", fileArray)
            .put("redaction", JSONObject().put("policyVersion", 1).put("appliedRules", rules).put("redactedCounts", redactionCounts))
            .put("truncation", JSONObject().put("truncated", dropped.isNotEmpty())
                .put("limitBytes", draft.sizeLimitBytes.coerceAtLeast(0)).put("actualBytes", actualBytes)
                .put("droppedItems", JSONArray(dropped)))
            .put("knownGaps", JSONArray().apply { draft.knownGaps.forEach { put(it.toJson()) } })
            .put("correlatedOperationIds", JSONArray(draft.correlatedOperationIds))
    }

    private fun isSafePath(path: String): Boolean = path.isNotBlank() && !path.startsWith('/') && '\\' !in path &&
        path.split('/').let { parts -> parts.size >= 2 && parts.none { it.isEmpty() || it == "." || it == ".." } }

    private fun decodeUtf8(bytes: ByteArray): String? {
        if (bytes.any { it == 0.toByte() }) return null
        return try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
        catch (_: Exception) { null }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sumCounts(entries: List<PreparedEntry>): Map<String, Int> {
        val result = linkedMapOf<String, Int>()
        entries.forEach { entry -> entry.counts.forEach { (name, count) -> result[name] = (result[name] ?: 0) + count } }
        return result
    }

    companion object {
        val REDACTION_RULE_NAMES = listOf(
            "authorization", "cookie", "credential_field", "email", "phone", "imei_meid",
            "raw_serial_property", "android_id", "mac_address", "account", "notification_content",
            "clipboard_content", "third_party_log"
        )
    }
}
