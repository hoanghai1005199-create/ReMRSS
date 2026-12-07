package top.zainzh.rearscreen.lab

/** Deterministic privacy filtering kept in sync with tools/lab_bundle/redaction.py. */
object LabRedactor {
    data class RedactionResult(val text: String, val countsByRule: Map<String, Int>)

    private data class Rule(val name: String, val pattern: Regex, val replacement: (MatchResult) -> String)

    private val logcatLine = Regex("^(.*?)(?:(([A-Za-z0-9_]+\\.)+[A-Za-z0-9_.]+)?\\s*)?([VDIWEAF])/([^:\\s]+):\\s*(.*)$")
    private val allowedSystemTags = setOf("DisplayManager", "WindowManager", "ActivityTaskManager", "InputDispatcher", "AndroidRuntime", "Shizuku")
    private val allowedAppTagPrefixes = listOf("ReMRSS", "MRSS")
    private val bareImei = Regex("(?<!\\d)\\d{15}(?!\\d)")
    private val bareMeid = Regex("(?<![A-Fa-f0-9])[A-Fa-f0-9]{14}(?![A-Fa-f0-9])")

    private val rules = listOf(
        Rule("authorization", Regex("(?i)\\b(?:authorization\\s*[\\\"']?\\s*[:=]\\s*[\\\"']?(?:bearer\\s+)?|bearer\\s+)[^\\s,;}\\\"']+")) { "[REDACTED_TOKEN]" },
        Rule("cookie", Regex("(?i)\\b(?:set-cookie|cookie)\\s*[:=]\\s*[^\\r\\n]+")) { "[REDACTED_COOKIE]" },
        Rule("credential_field", Regex("(?i)(\\b(?:access_token|refresh_token|token|password|passwd)\\s*[\\\"']?\\s*[:=]\\s*[\\\"']?)([^\\s,;}\\\"']+)([\\\"']?)")) {
            it.groupValues[1] + "[REDACTED_CREDENTIAL]" + it.groupValues[3]
        },
        Rule("email", Regex("\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b", RegexOption.IGNORE_CASE)) { "[REDACTED_EMAIL]" },
        Rule("phone", Regex("(?<!\\w)(?:\\+\\d{1,3}[ -]?)?(?:\\d[ -]?){9,14}\\d(?!\\w)")) { "[REDACTED_PHONE]" },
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
