package top.zainzh.rearscreen.lab

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Deterministic privacy filtering kept in sync with tools/lab_bundle/redaction.py. */
object LabRedactor {
    data class RedactionResult(val text: String, val countsByRule: Map<String, Int>)

    private data class Rule(val name: String, val pattern: Regex, val replacement: (MatchResult) -> String)

    private val logcatLine = Regex("^(.*?)(?:(([A-Za-z0-9_]+\\.)+[A-Za-z0-9_.]+)?\\s*)?([VDIWEAF])/([^:\\s]+):\\s*(.*)$")
    private val allowedSystemTags = setOf("DisplayManager", "WindowManager", "ActivityTaskManager", "InputDispatcher", "AndroidRuntime", "Shizuku")
    private val allowedAppTagPrefixes = listOf(
        "ReMRSS", "MRSS", "RearScreen", "TaskService", "VirtualRear", "AiRearWallpaper", "RearCompatibility"
    )
    private val bareImei = Regex("(?<!\\d)\\d{15}(?!\\d)")
    private val bareMeid = Regex("(?<![A-Fa-f0-9])[A-Fa-f0-9]{14}(?![A-Fa-f0-9])")

    private val rules = listOf(
        Rule("authorization", Regex("(?i)(\\b(?:authorization\\s*[\\\"']?\\s*[:=]\\s*[\\\"']?(?:bearer\\s+)?|bearer\\s+))[^\\s,;}\\\"']+")) {
            it.groupValues[1] + "[REDACTED_TOKEN]"
        },
        Rule("cookie", Regex("(?i)\\b(?:set-cookie|cookie)\\s*[:=]\\s*[^\\r\\n]+")) { "[REDACTED_COOKIE]" },
        Rule("credential_field", Regex("(?i)(\\b(?:access_token|refresh_token|token|password|passwd)\\s*[\\\"']?\\s*[:=]\\s*[\\\"']?)([^\\s,;}\\\"']+)([\\\"']?)")) {
            it.groupValues[1] + "[REDACTED_CREDENTIAL]" + it.groupValues[3]
        },
        Rule("email", Regex("\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b", RegexOption.IGNORE_CASE)) { "[REDACTED_EMAIL]" },
        Rule("phone", Regex("(?<!\\w)(?!\\d{13}(?!\\d))(?:\\+\\d{1,3}[ -]?)?(?:\\d[ -]?){9,14}\\d(?!\\w)")) { "[REDACTED_PHONE]" },
        Rule("imei_meid", Regex("(?i)\\b(?:imei|meid)\\s*[:=]?\\s*[0-9a-f-]{14,18}\\b")) { "[REDACTED_DEVICE_ID]" },
        Rule("raw_serial_property", Regex("(?i)\\b(?:ro\\.(?:boot\\.)?serialno|ro\\.ril\\.oem\\.sno|(?:device)?serial(?:number)?)\\s*[:=]\\s*[^\\s,;}]+")) { "[REDACTED_SERIAL]" },
        Rule("android_id", Regex("(?i)\\b(?:android_id|ssa_id)\\s*[:=]\\s*[^\\s,;}]+")) { "[REDACTED_DEVICE_ID]" },
        Rule("mac_address", Regex("(?i)\\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\\b")) { "[REDACTED_MAC]" },
        fieldRule("account", Regex("(?i)(\\b(?:Account\\s*\\{\\s*name|account(?:Name|_name)|user(?:Name|_name)|username)\\s*[\\\"']?\\s*[:=]\\s*)(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^,}\\r\\n]+)"), "[REDACTED_ACCOUNT]"),
        fieldRule("notification_content", Regex("(?i)(\\b(?:android\\.(?:text|bigText|subText|title|summaryText)|tickerText)\\s*[\\\"']?\\s*[:=]\\s*)(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^,}\\r\\n]+)"), "[REDACTED_NOTIFICATION]"),
        fieldRule("clipboard_content", Regex("(?i)(\\b(?:mPrimaryClip|ClipData|clipboard(?:Content|Text)?)\\s*[\\\"']?\\s*(?:[=:]\\s*|\\{\\s*))(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^,\\r\\n]+)"), "[REDACTED_CLIPBOARD]")
    )

    private fun fieldRule(name: String, pattern: Regex, marker: String) = Rule(name, pattern) { match ->
        val raw = match.groupValues[2]
        val wrapped = raw.length >= 2 && raw.first() == raw.last() && (raw.first() == '\"' || raw.first() == '\'')
        match.groupValues[1] + if (wrapped) "${raw.first()}$marker${raw.last()}" else marker
    }

    fun redact(text: String): RedactionResult {
        redactJson(text)?.let { return it }
        val counts = linkedMapOf<String, Int>()
        val relevant = buildString {
            text.split(Regex("(?<=\\n)")).forEach { line ->
                if (line.isEmpty()) return@forEach
                if (isRelevantLogLine(line.trimEnd('\r', '\n'))) append(line)
                else counts["third_party_log"] = (counts["third_party_log"] ?: 0) + 1
            }
        }
        var result = relevant
        val (withoutImei, imeiCount) = bareImei.replaceAndCount(result, "[REDACTED_DEVICE_ID]")
        result = withoutImei
        if (imeiCount > 0) counts["imei_meid"] = (counts["imei_meid"] ?: 0) + imeiCount
        val (withoutMeid, meidCount) = bareMeid.replaceAndCount(result, "[REDACTED_DEVICE_ID]")
        result = withoutMeid
        if (meidCount > 0) counts["imei_meid"] = (counts["imei_meid"] ?: 0) + meidCount
        for (rule in rules) {
            var count = 0
            result = rule.pattern.replace(result) { match -> count++; rule.replacement(match) }
            if (count > 0) counts[rule.name] = (counts[rule.name] ?: 0) + count
        }
        return RedactionResult(result, counts)
    }

    /** Redact JSON values as data so structured numeric fields (especially epoch milliseconds) stay numeric. */
    private fun redactJson(text: String): RedactionResult? {
        val trimmed = text.trimStart()
        if (!trimmed.startsWith('{') && !trimmed.startsWith('[')) return null
        return runCatching { redactJsonDocument(text) }.getOrNull()
    }

    /** Redact a known JSON document, including valid scalar roots, without treating a number as phone text. */
    internal fun redactJsonDocument(text: String): RedactionResult {
        require(LabJsonTruncation.isValidJson(text)) { "Invalid JSON document" }
        val root = runCatching {
            JSONTokener(text).let { tokener ->
                val value = tokener.nextValue()
                if (tokener.nextClean() != '\u0000') throw IllegalArgumentException("Trailing data after JSON value")
                value
            }
        }.getOrElse { throw IllegalArgumentException("Invalid JSON document", it) }
        val counts = linkedMapOf<String, Int>()
        val redacted = redactJsonValue(root, counts)
        val serialized = if (redacted is String) JSONObject.quote(redacted) else redacted.toString()
        return RedactionResult(serialized, counts)
    }

    private fun redactJsonValue(value: Any?, counts: MutableMap<String, Int>): Any? {
        if (value == null || value === JSONObject.NULL) return value
        if (value is JSONObject) {
            val result = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val childKey = keys.next()
                val child = value.opt(childKey)
                val sensitiveRule = sensitiveJsonFieldRule(childKey)
                if (sensitiveRule?.first == "authorization") {
                    if (child != null && child !== JSONObject.NULL) {
                        counts[sensitiveRule.first] = (counts[sensitiveRule.first] ?: 0) + 1
                    }
                    continue
                }
                if (sensitiveRule != null && child != null && child !== JSONObject.NULL) {
                    counts[sensitiveRule.first] = (counts[sensitiveRule.first] ?: 0) + 1
                    result.put(childKey, sensitiveRule.second)
                } else {
                    result.put(childKey, redactJsonValue(child, counts))
                }
            }
            return result
        }
        if (value is JSONArray) {
            val result = JSONArray()
            for (index in 0 until value.length()) result.put(redactJsonValue(value.opt(index), counts))
            return result
        }
        if (value is String) {
            val redacted = redactTextValue(value)
            redacted.countsByRule.forEach { (name, count) -> counts[name] = (counts[name] ?: 0) + count }
            return redacted.text
        }
        return value
    }

    private fun sensitiveJsonFieldRule(key: String): Pair<String, String>? = when {
        key.matches(Regex("(?i).*(phone|mobile|telephone).*")) -> "phone" to "[REDACTED_PHONE]"
        key.matches(Regex("(?i).*(imei|meid).*")) -> "imei_meid" to "[REDACTED_DEVICE_ID]"
        key.matches(Regex("(?i).*(serial|serialnumber).*")) -> "raw_serial_property" to "[REDACTED_SERIAL]"
        key.matches(Regex("(?i).*(android_id|ssa_id).*")) -> "android_id" to "[REDACTED_DEVICE_ID]"
        key.matches(Regex("(?i).*(access_token|refresh_token|token|password|passwd).*")) ->
            "credential_field" to "[REDACTED_CREDENTIAL]"
        key.matches(Regex("(?i).*(authorization|bearer).*")) -> "authorization" to "[REDACTED_TOKEN]"
        key.matches(Regex("(?i).*(email|e_mail).*")) -> "email" to "[REDACTED_EMAIL]"
        key.matches(Regex("(?i).*(account|username|user_name).*")) -> "account" to "[REDACTED_ACCOUNT]"
        key.matches(Regex("(?i).*(cookie).*")) -> "cookie" to "[REDACTED_COOKIE]"
        key.matches(Regex("(?i).*(android\\.(text|bigText|subText|title|summaryText)|tickerText).*")) ->
            "notification_content" to "[REDACTED_NOTIFICATION]"
        key.matches(Regex("(?i).*(mPrimaryClip|ClipData|clipboard(Content|Text)?).*")) ->
            "clipboard_content" to "[REDACTED_CLIPBOARD]"
        else -> null
    }

    private fun redactTextValue(text: String): RedactionResult {
        val counts = linkedMapOf<String, Int>()
        var result = text
        val (withoutImei, imeiCount) = bareImei.replaceAndCount(result, "[REDACTED_DEVICE_ID]")
        result = withoutImei
        if (imeiCount > 0) counts["imei_meid"] = imeiCount
        val (withoutMeid, meidCount) = bareMeid.replaceAndCount(result, "[REDACTED_DEVICE_ID]")
        result = withoutMeid
        if (meidCount > 0) counts["imei_meid"] = (counts["imei_meid"] ?: 0) + meidCount
        rules.forEach { rule ->
            var count = 0
            result = rule.pattern.replace(result) { match -> count++; rule.replacement(match) }
            if (count > 0) counts[rule.name] = (counts[rule.name] ?: 0) + count
        }
        return RedactionResult(result, counts)
    }

    private fun Regex.replaceAndCount(input: String, replacement: String): Pair<String, Int> {
        var count = 0
        val result = replace(input) { count++; replacement }
        return result to count
    }

    private fun isRelevantLogLine(line: String): Boolean {
        val match = logcatLine.matchEntire(line) ?: return true
        val process = match.groupValues[2].trim()
        val tag = match.groupValues[5]
        return (process == "top.zainzh.rearscreen" || process.startsWith("top.zainzh.rearscreen.")) ||
            tag in allowedSystemTags || allowedAppTagPrefixes.any(tag::startsWith)
    }
}
