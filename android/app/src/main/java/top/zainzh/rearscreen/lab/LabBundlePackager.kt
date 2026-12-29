package top.zainzh.rearscreen.lab

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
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
        val prepared = draft.entries.map { prepare(it, draft.captureMode) }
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

    @JvmOverloads
    fun writeZip(
        draft: LabBundleDraft,
        selectedPaths: Set<String>,
        output: File,
        releaseIsolationOverride: LabReleaseIsolationState? = null,
    ): File {
        require(selectedPaths.all { path -> draft.entries.any { it.path == path } }) { "selectedPaths contains an unknown entry" }
        val included = draft.entries.filter { it.path in selectedPaths }.sortedBy { it.optional }
            .map { prepare(it, draft.captureMode) }.toMutableList()
        val dropped = ArrayList<String>()
        val knownGaps = draft.knownGaps.toMutableList()
        var contentTruncated = false
        output.parentFile?.mkdirs()

        while (true) {
            val contentBytes = included.sumOf { it.bytes.size.toLong() }
            val counts = sumCounts(included)
            val manifest = buildManifest(
                draft, included, counts, contentBytes, dropped,
                releaseIsolationOverride ?: draft.releaseIsolation, knownGaps, contentTruncated
            )
            writeArchive(output, manifest, included)
            if (draft.sizeLimitBytes <= 0 || output.length() <= draft.sizeLimitBytes) return output

            val optional = included.lastOrNull { it.source.optional }
            if (optional != null) {
                included.remove(optional)
                dropped += optional.source.path
                addSizeLimitGap(knownGaps)
                continue
            }

            val oldestLog = included.firstOrNull { it.source.category == "log" }
            if (oldestLog != null) {
                val trimmed = trimOldestLogLines(oldestLog)
                if (trimmed == null) {
                    included.remove(oldestLog)
                    dropped += oldestLog.source.path
                } else {
                    included[included.indexOf(oldestLog)] = trimmed
                    contentTruncated = true
                }
                addSizeLimitGap(knownGaps)
                continue
            }

            val coreEntry = included
                .filter { it.source.category == "snapshot" || it.source.category == "diagnostics" }
                .maxByOrNull { it.bytes.size }
            if (coreEntry != null) {
                val overflow = output.length() - draft.sizeLimitBytes
                val reduction = maxOf(overflow + 256L, coreEntry.bytes.size / 8L)
                val availableBytes = (coreEntry.bytes.size.toLong() - reduction).coerceAtLeast(1L)
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val reduced = truncateCoreEntry(coreEntry, availableBytes)
                if (reduced != null && !reduced.bytes.contentEquals(coreEntry.bytes)) {
                    included[included.indexOf(coreEntry)] = reduced
                    contentTruncated = true
                    addSizeLimitGap(knownGaps)
                    continue
                }
            }

            output.delete()
            throw IllegalArgumentException("Unable to fit manifest and required bundle evidence within ${draft.sizeLimitBytes} bytes")
        }
    }

    private fun prepare(entry: LabBundleEntry, captureMode: String): PreparedEntry {
        require(isSafePath(entry.path)) { "unsafe archive path: ${entry.path}" }
        val expectedCategory = when (entry.path.substringBefore('/')) {
            "snapshots" -> "snapshot"
            "logs" -> "log"
            "diagnostics" -> "diagnostics"
            "attachments" -> "attachment"
            else -> null
        }
        require(expectedCategory == entry.category) { "category does not match path: ${entry.path}" }
        val isText = entry.category == "snapshot" || entry.category == "log" || entry.category == "diagnostics"
        val decoded = decodeUtf8(entry.content)
        require(!isText || decoded != null) { "Text entry is not valid UTF-8: ${entry.path}" }
        require(!entry.path.endsWith(".json", ignoreCase = true) || decoded != null) {
            "JSON entry is not valid UTF-8: ${entry.path}"
        }
        if (decoded == null) return PreparedEntry(entry, entry.content, emptyMap(), false)
        val isJsonPath = entry.path.endsWith(".json", ignoreCase = true)
        val redacted = if (isJsonPath) LabRedactor.redactJsonDocument(decoded) else LabRedactor.redact(decoded)
        if (isJsonPath) requireValidJson(redacted.text, entry.path)
        if (captureMode == "SESSION_CAPTURE" && entry.path == "logs/session_logcat.txt") {
            require(LabSessionLogcatFilter.hasSafeSummaryLines(redacted.text)) {
                "Log entry contains text outside the restricted timestamp summary: ${entry.path}"
            }
        }
        val counts = entry.redactionCounts.toMutableMap()
        redacted.countsByRule.forEach { (name, count) -> counts[name] = (counts[name] ?: 0) + count }
        return PreparedEntry(entry, redacted.text.toByteArray(Charsets.UTF_8), counts, true)
    }

    private fun buildManifest(
        draft: LabBundleDraft,
        files: List<PreparedEntry>,
        counts: Map<String, Int>,
        actualBytes: Long,
        dropped: List<String>,
        releaseIsolation: LabReleaseIsolationState,
        knownGaps: List<LabKnownGap>,
        contentTruncated: Boolean,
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
            .put("releaseIsolation", releaseIsolation.toJson())
            .put("activeOverrides", JSONArray().apply { draft.activeOverrides.forEach { put(it.toJson()) } })
            .put("files", fileArray)
            .put("redaction", JSONObject().put("policyVersion", 1).put("appliedRules", rules).put("redactedCounts", redactionCounts))
            .put("truncation", JSONObject().put("truncated", dropped.isNotEmpty() || contentTruncated)
                .put("limitBytes", draft.sizeLimitBytes.coerceAtLeast(0)).put("actualBytes", actualBytes)
                .put("droppedItems", JSONArray(dropped)))
            .put("knownGaps", JSONArray().apply { knownGaps.forEach { put(it.toJson()) } })
            .put("correlatedOperationIds", JSONArray(draft.correlatedOperationIds))
    }

    private fun writeArchive(output: File, manifest: JSONObject, included: List<PreparedEntry>) {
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
    }

    private fun trimOldestLogLines(entry: PreparedEntry): PreparedEntry? {
        val text = decodeUtf8(entry.bytes) ?: return null
        val lines = text.lineSequence().filter(String::isNotEmpty).toList()
        if (lines.size <= 1) return null
        val remaining = lines.drop((lines.size / 2).coerceAtLeast(1))
        val bytes = (remaining.joinToString("\n") + if (remaining.isEmpty()) "" else "\n").toByteArray(Charsets.UTF_8)
        return entry.copy(bytes = bytes)
    }

    private fun truncateCoreEntry(entry: PreparedEntry, targetBytes: Int): PreparedEntry? {
        val text = decodeUtf8(entry.bytes) ?: return null
        val bytes = if (entry.source.path.endsWith(".json", ignoreCase = true)) {
            LabJsonTruncation.truncate(text, targetBytes)?.toByteArray(Charsets.UTF_8) ?: return null
        } else {
            truncateUtf8Text(text, targetBytes).toByteArray(Charsets.UTF_8)
        }
        return entry.copy(bytes = bytes)
    }

    private fun truncateUtf8Text(text: String, maxBytes: Int): String {
        val marker = "\n[truncated]\n"
        val markerBytes = marker.toByteArray(Charsets.UTF_8).size
        val payloadLimit = (maxBytes - markerBytes).coerceAtLeast(0)
        val result = StringBuilder()
        var index = 0
        var usedBytes = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val encodedBytes = when {
                codePoint <= 0x7f -> 1
                codePoint <= 0x7ff -> 2
                codePoint <= 0xffff -> 3
                else -> 4
            }
            if (usedBytes + encodedBytes > payloadLimit) break
            result.appendCodePoint(codePoint)
            usedBytes += encodedBytes
            index += charCount
        }
        if (markerBytes <= maxBytes) result.append(marker)
        return result.toString()
    }

    private fun addSizeLimitGap(knownGaps: MutableList<LabKnownGap>) {
        if (knownGaps.none { it.probe == "bundle" && it.reason == "truncated_size_cap" }) {
            knownGaps += LabKnownGap("bundle", "truncated_size_cap", "Evidence was reduced to keep the final ZIP within its byte limit.")
        }
    }

    private fun requireValidJson(text: String, path: String) {
        require(parseJson(text) != null) { "JSON entry is invalid after redaction: $path" }
    }

    private fun parseJson(text: String): Any? = runCatching {
        require(LabJsonTruncation.isValidJson(text)) { "Invalid JSON document" }
        JSONTokener(text).let { tokener ->
            val value = tokener.nextValue()
            require(tokener.nextClean() == '\u0000') { "Trailing data after JSON value" }
            value
        }
    }.getOrNull()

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
