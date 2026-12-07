package top.zainzh.rearscreen.lab

/** Selects only timestamped ReMRSS or rear-display system logcat rows in one capture window. */
class LabSessionLogcatFilter {
    data class Result(
        val text: String,
        val droppedThirdPartyLines: Int,
        val droppedOutsideWindowLines: Int,
        val redactionCounts: Map<String, Int>,
    )

    private data class ParsedLine(
        val timestamp: String,
        val pid: String,
        val tid: String,
        val process: String?,
        val priority: Char,
        val tag: String,
        val message: String,
    ) {
        fun forRedaction(): String {
            val appTag = APP_TAG_PREFIXES.any(tag::startsWith)
            val redactorTag = if (tag in SYSTEM_TAGS || appTag) tag else "ReMRSS"
            val originalTag = if (redactorTag == tag && process == null) "" else " [${process?.let { "$it/" }.orEmpty()}$tag]"
            return "$priority/$redactorTag: $timestamp pid=$pid tid=$tid$originalTag $message"
        }
    }

    private val threadTimeLine = Regex("^(\\d{10}(?:\\.\\d{1,3})?)\\s+(\\d+)\\s+(\\d+)\\s+(?:(top\\.zainzh\\.rearscreen(?:\\.[A-Za-z0-9_]+)*)\\s+)?([VDIWEAF])\\s+([^:\\s]+):\\s?(.*)$")

    fun filter(logcat: String, startedAtMs: Long, endedAtMs: Long): Result {
        require(endedAtMs >= startedAtMs) { "endedAtMs must not precede startedAtMs" }
        var thirdParty = 0
        var outsideWindow = 0
        val selected = mutableListOf<ParsedLine>()
        logcat.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val match = threadTimeLine.matchEntire(line)
            if (match == null) {
                thirdParty++
                return@forEach
            }
            val timestamp = match.groupValues[1]
            val timestampMs = (timestamp.toDouble() * 1000).toLong()
            if (timestampMs !in startedAtMs..endedAtMs) {
                outsideWindow++
                return@forEach
            }
            val process = match.groupValues[4].ifEmpty { null }
            val priority = match.groupValues[5].single()
            val tag = match.groupValues[6]
            val appLog = process != null || APP_TAG_PREFIXES.any(tag::startsWith)
            val systemLog = tag in SYSTEM_TAGS &&
                (priority in "WEAF" || (priority in "ID" && isStateLine(match.groupValues[7])))
            if (appLog || systemLog) {
                selected += ParsedLine(timestamp, match.groupValues[2], match.groupValues[3], process,
                    priority, tag, match.groupValues[7])
            } else thirdParty++
        }
        // Normalize to the slash-delimited form understood by LabRedactor and the shared bundle validator.
        val normalized = selected.joinToString(separator = "\n", postfix = if (selected.isEmpty()) "" else "\n") {
            it.forRedaction()
        }
        val redacted = LabRedactor.redact(normalized)
        return Result(redacted.text, thirdParty, outsideWindow, redacted.countsByRule)
    }

    private fun isStateLine(message: String): Boolean = STATE_WORDS.any { message.contains(it, ignoreCase = true) }

    companion object {
        private val APP_TAG_PREFIXES = listOf("ReMRSS", "MRSS", "RearScreen", "TaskService", "VirtualRear")
        private val SYSTEM_TAGS = setOf(
            "DisplayManager", "WindowManager", "ActivityTaskManager", "InputDispatcher", "AndroidRuntime", "Shizuku"
        )
        private val STATE_WORDS = listOf(
            "state", "display", "window", "activity", "input", "device", "rear", "focus", "mode", "rotation",
            "connected", "disconnected", "created", "removed", "changed", "enable", "disable"
        )
    }
}
