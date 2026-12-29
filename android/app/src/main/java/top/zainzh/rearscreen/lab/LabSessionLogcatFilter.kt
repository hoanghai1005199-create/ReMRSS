package top.zainzh.rearscreen.lab

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Retains only timestamps and typed source/severity markers, never log message bodies. */
class LabSessionLogcatFilter {
    data class Result(
        val text: String,
        val droppedThirdPartyLines: Int,
        val droppedOutsideWindowLines: Int,
        val redactionCounts: Map<String, Int>,
    )

    private data class ParsedLine(
        val timestampMs: Long,
        val priority: Char,
        val tag: String,
    ) {
        fun summaryLine() = "$priority/$tag: timestampMs=$timestampMs"
    }

    private val epochLine = Regex("^(\\d{10}(?:\\.\\d{1,9})?)\\s+(\\d+)\\s+(\\d+)\\s+(?:(top\\.zainzh\\.rearscreen(?:\\.[A-Za-z0-9_]+)*)\\s+)?([VDIWEAF])\\s+([^:\\s]+):\\s?(.*)$")
    private val threadTimeLine = Regex("^(\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\d+)\\s+(\\d+)\\s+(?:(top\\.zainzh\\.rearscreen(?:\\.[A-Za-z0-9_]+)*)\\s+)?([VDIWEAF])\\s+([^:\\s]+):\\s?(.*)$")

    fun filter(logcat: String, startedAtMs: Long, endedAtMs: Long): Result {
        require(endedAtMs >= startedAtMs) { "endedAtMs must not precede startedAtMs" }
        var thirdParty = 0
        var outsideWindow = 0
        val selected = mutableListOf<ParsedLine>()
        logcat.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val epochMatch = epochLine.matchEntire(line)
            val threadMatch = if (epochMatch == null) threadTimeLine.matchEntire(line) else null
            if (epochMatch == null && threadMatch == null) {
                thirdParty++
                return@forEach
            }
            val match = epochMatch ?: checkNotNull(threadMatch)
            val timestampMs = if (epochMatch != null) parseEpochTimestamp(match.groupValues[1])
                else parseThreadtimeTimestamp(match.groupValues[1], startedAtMs)
            if (timestampMs !in startedAtMs..endedAtMs) {
                outsideWindow++
                return@forEach
            }
            val process = match.groupValues[4].ifEmpty { null }
            val priority = match.groupValues[5].single()
            val sourceTag = match.groupValues[6]
            val message = match.groupValues[7]
            val appTag = APP_TAG_PREFIXES.firstOrNull(sourceTag::startsWith)
            val appLog = process != null || appTag != null
            // AndroidRuntime is intentionally excluded: logcat rows do not identify which app crashed.
            val systemLog = sourceTag in SYSTEM_TAGS &&
                (priority in "WEAF" || (priority in "ID" && isStateLine(message)))
            val safeTag = when {
                appLog -> appTag ?: "ReMRSS"
                systemLog -> sourceTag
                else -> null
            }
            if (safeTag == null) {
                thirdParty++
            } else {
                selected += ParsedLine(timestampMs, priority, safeTag)
            }
        }
        val summary = selected.joinToString(separator = "\n", postfix = if (selected.isEmpty()) "" else "\n") {
            it.summaryLine()
        }
        return Result(summary, thirdParty, outsideWindow, emptyMap())
    }

    private fun isStateLine(message: String): Boolean = STATE_WORDS.any { message.contains(it, ignoreCase = true) }

    private fun parseEpochTimestamp(timestamp: String): Long {
        val secondsPart = timestamp.substringBefore('.')
        val fractionPart = timestamp.substringAfter('.', "").padEnd(3, '0').take(3)
        return secondsPart.toLong() * 1000L + fractionPart.toInt()
    }

    private fun parseThreadtimeTimestamp(timestamp: String, startedAtMs: Long): Long {
        val month = timestamp.substring(0, 2).toInt()
        val day = timestamp.substring(3, 5).toInt()
        val hour = timestamp.substring(6, 8).toInt()
        val minute = timestamp.substring(9, 11).toInt()
        val second = timestamp.substring(12, 14).toInt()
        val millis = timestamp.substring(15, 18).toInt()
        val zone = ZoneId.systemDefault()
        val referenceYear = Instant.ofEpochMilli(startedAtMs).atZone(zone).year
        return (referenceYear - 1..referenceYear + 1).mapNotNull { year ->
            runCatching {
                LocalDateTime.of(year, month, day, hour, minute, second, millis * 1_000_000)
                    .atZone(zone).toInstant().toEpochMilli()
            }.getOrNull()
        }.minByOrNull { kotlin.math.abs(it - startedAtMs) } ?: startedAtMs
    }

    companion object {
        private val APP_TAG_PREFIXES = listOf(
            "ReMRSS", "MRSS", "RearScreen", "TaskService", "VirtualRear", "AiRearWallpaper", "RearCompatibility"
        )
        private val SYSTEM_TAGS = setOf(
            "DisplayManager", "WindowManager", "ActivityTaskManager", "InputDispatcher", "Shizuku"
        )
        private val EXPORTED_TAGS = APP_TAG_PREFIXES + SYSTEM_TAGS
        private val SAFE_SUMMARY_LINE = Regex("^[VDIWEAF]/([^:]+): timestampMs=\\d+$")
        private val STATE_WORDS = listOf(
            "state", "display", "window", "activity", "input", "device", "rear", "focus", "mode", "rotation",
            "connected", "disconnected", "created", "removed", "changed", "enable", "disable"
        )

        internal fun hasSafeSummaryLines(text: String): Boolean = text.lineSequence()
            .filter(String::isNotBlank)
            .all { line -> SAFE_SUMMARY_LINE.matchEntire(line)?.groupValues?.get(1) in EXPORTED_TAGS }
    }
}
