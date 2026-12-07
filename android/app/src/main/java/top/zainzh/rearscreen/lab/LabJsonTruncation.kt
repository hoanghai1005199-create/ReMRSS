package top.zainzh.rearscreen.lab

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.charset.StandardCharsets

/** Bounded, JSON-preserving reduction that keeps the newest array records and valid syntax. */
internal object LabJsonTruncation {
    fun isValidJson(text: String): Boolean = StrictJsonValidator(text).isValid()

    fun truncate(text: String, maxBytes: Int): String? {
        require(maxBytes > 0) { "maxBytes must be positive" }
        if (text.toByteArray(StandardCharsets.UTF_8).size <= maxBytes) return text
        val root = parse(text) ?: return null
        while (serializeJson(root).toByteArray(StandardCharsets.UTF_8).size > maxBytes) {
            val previousSize = serializeJson(root).toByteArray(StandardCharsets.UTF_8).size
            val reduced = removeOldestArrayItems(root) || shortenLargestString(root)
            if (!reduced || serializeJson(root).toByteArray(StandardCharsets.UTF_8).size >= previousSize) {
                val minimal = JSONObject().put("truncated", true).toString()
                return minimal.takeIf { it.toByteArray(StandardCharsets.UTF_8).size <= maxBytes }
            }
        }
        return serializeJson(root)
    }

    private fun serializeJson(value: Any): String = if (value is String) JSONObject.quote(value) else value.toString()

    private fun parse(text: String): Any? = runCatching {
        require(isValidJson(text)) { "Invalid JSON document" }
        JSONTokener(text).let { tokener ->
            val value = tokener.nextValue()
            require(tokener.nextClean() == '\u0000') { "Trailing data after JSON value" }
            value
        }
    }.getOrNull()

    private fun removeOldestArrayItems(value: Any): Boolean {
        if (value is JSONObject) {
            val keys = value.keys()
            while (keys.hasNext()) {
                val child = value.opt(keys.next()) ?: continue
                if (child is JSONArray && child.length() > 0) {
                    repeat((child.length() / 2).coerceAtLeast(1)) { child.remove(0) }
                    return true
                }
                if ((child is JSONObject || child is JSONArray) && removeOldestArrayItems(child)) return true
            }
        } else if (value is JSONArray) {
            for (index in 0 until value.length()) {
                val child = value.opt(index) ?: continue
                if ((child is JSONObject || child is JSONArray) && removeOldestArrayItems(child)) return true
            }
            if (value.length() > 0) {
                repeat((value.length() / 2).coerceAtLeast(1)) { value.remove(0) }
                return true
            }
        }
        return false
    }

    private fun shortenLargestString(value: Any): Boolean {
        if (value is JSONObject) {
            var largestKey: String? = null
            var largestValue = ""
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val child = value.opt(key) ?: continue
                if (child is String && child.length > largestValue.length) {
                    largestKey = key
                    largestValue = child
                }
            }
            if (largestKey != null && largestValue.isNotEmpty()) {
                value.put(largestKey, shortenedValue(largestValue))
                return true
            }
            val nestedKeys = value.keys()
            while (nestedKeys.hasNext()) {
                val child = value.opt(nestedKeys.next()) ?: continue
                if ((child is JSONObject || child is JSONArray) && shortenLargestString(child)) return true
            }
        } else if (value is JSONArray) {
            for (index in 0 until value.length()) {
                val child = value.opt(index) ?: continue
                if (child is String) {
                    value.put(index, shortenedValue(child))
                    return true
                }
                if ((child is JSONObject || child is JSONArray) && shortenLargestString(child)) return true
            }
        }
        return false
    }

    private fun shortenedValue(value: String): String {
        val codePoints = value.codePointCount(0, value.length)
        val end = value.offsetByCodePoints(0, codePoints / 2)
        val candidate = value.substring(0, end) + "…[truncated]"
        return if (candidate.length < value.length) candidate else ""
    }
}

/** JSONTokener accepts JavaScript-like input; bundles require strict RFC 8259 syntax. */
private class StrictJsonValidator(private val source: String) {
    private var index = 0

    fun isValid(): Boolean = runCatching {
        skipWhitespace()
        parseValue(0)
        skipWhitespace()
        index == source.length
    }.getOrDefault(false)

    private fun parseValue(depth: Int) {
        require(depth <= MAX_DEPTH && index < source.length) { "Missing JSON value" }
        when (source[index]) {
            '{' -> parseObject(depth + 1)
            '[' -> parseArray(depth + 1)
            '"' -> parseString()
            't' -> parseLiteral("true")
            'f' -> parseLiteral("false")
            'n' -> parseLiteral("null")
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("Invalid JSON value")
        }
    }

    private fun parseObject(depth: Int) {
        index++
        skipWhitespace()
        if (consume('}')) return
        while (true) {
            require(index < source.length && source[index] == '"') { "Object key must be a string" }
            parseString()
            skipWhitespace()
            require(consume(':')) { "Missing object separator" }
            skipWhitespace()
            parseValue(depth)
            skipWhitespace()
            if (consume('}')) return
            require(consume(',')) { "Missing object delimiter" }
            skipWhitespace()
        }
    }

    private fun parseArray(depth: Int) {
        index++
        skipWhitespace()
        if (consume(']')) return
        while (true) {
            parseValue(depth)
            skipWhitespace()
            if (consume(']')) return
            require(consume(',')) { "Missing array delimiter" }
            skipWhitespace()
        }
    }

    private fun parseString() {
        require(consume('"')) { "Expected string" }
        while (index < source.length) {
            when (val character = source[index++]) {
                '"' -> return
                '\\' -> {
                    require(index < source.length) { "Incomplete escape" }
                    when (source[index++]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                        'u' -> {
                            require(index + 4 <= source.length) { "Incomplete unicode escape" }
                            repeat(4) { require(source[index++].digitToIntOrNull(16) != null) { "Invalid unicode escape" } }
                        }
                        else -> throw IllegalArgumentException("Invalid string escape")
                    }
                }
                else -> require(character >= ' ') { "Unescaped control character" }
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun parseNumber() {
        consume('-')
        require(index < source.length) { "Incomplete number" }
        if (consume('0')) {
            require(index >= source.length || source[index] !in '0'..'9') { "Leading zero" }
        } else {
            require(source[index] in '1'..'9') { "Invalid integer" }
            while (index < source.length && source[index] in '0'..'9') index++
        }
        if (consume('.')) {
            require(index < source.length && source[index] in '0'..'9') { "Missing fraction" }
            while (index < source.length && source[index] in '0'..'9') index++
        }
        if (index < source.length && (source[index] == 'e' || source[index] == 'E')) {
            index++
            if (index < source.length && (source[index] == '+' || source[index] == '-')) index++
            require(index < source.length && source[index] in '0'..'9') { "Missing exponent" }
            while (index < source.length && source[index] in '0'..'9') index++
        }
    }

    private fun parseLiteral(literal: String) {
        require(source.regionMatches(index, literal, 0, literal.length)) { "Invalid literal" }
        index += literal.length
    }

    private fun skipWhitespace() {
        while (index < source.length && source[index] in JSON_WHITESPACE) index++
    }

    private fun consume(character: Char): Boolean {
        if (index >= source.length || source[index] != character) return false
        index++
        return true
    }

    private companion object {
        const val MAX_DEPTH = 256
        val JSON_WHITESPACE = setOf(' ', '\t', '\r', '\n')
    }
}
