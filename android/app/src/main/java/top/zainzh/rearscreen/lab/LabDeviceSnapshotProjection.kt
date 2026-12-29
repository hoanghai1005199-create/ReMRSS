package top.zainzh.rearscreen.lab

import top.zainzh.rearscreen.CompatibilityDiagnosticsExport
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Projects privileged device output onto the small inventory needed by compatibility tooling. */
internal object LabDeviceSnapshotProjection {
    private val DUMPSYS_DISPLAY_INFO_ASSIGNMENT = Regex(
        "(?i)^\\s*(?:Display\\s+(\\d+):\\s*)?(?:mBaseDisplayInfo|mOverrideDisplayInfo)\\s*=\\s*DisplayInfo\\s*\\{"
    )

    data class Result(
        val compatibilityJson: String,
        val rearStateJson: String,
        val viewportJson: String?,
        val displayText: String,
        val windowText: String,
        val inputText: String,
        val geteventText: String,
    )

    private data class Display(
        val id: Int,
        val width: Int,
        val height: Int,
        val densityDpi: Int,
        val type: Any,
        val isInternal: Boolean,
    )

    private data class TouchDevice(
        val maxX: Int,
        val maxY: Int,
        val direct: Boolean,
        val associatedDisplayId: Int?,
    )

    fun project(
        compatibilityRaw: String?,
        rearStateRaw: String?,
        viewportRaw: String?,
        displayDump: String? = null,
        inputDump: String? = null,
        geteventDump: String? = null,
    ): Result {
        val rawCompatibility = parseObject(compatibilityRaw)
        val rawRearState = parseObject(rearStateRaw)
        val selectedId = (intValue(rawRearState, "selectedId", "rearDisplayId", "displayId")
            ?: rawCompatibility.optJSONObject("display")?.let { intValue(it, "selectedId") })
            ?.takeIf { it > 0 }
        val displays = linkedMapOf<Int, Display>()
        readDisplays(rawCompatibility).forEach { displays[it.id] = it }
        readDisplays(rawRearState).forEach { displays.putIfAbsent(it.id, it) }
        if (displays.isEmpty()) readDumpsysDisplays(displayDump).forEach { displays[it.id] = it }
        val safeDisplays = displays.values.sortedBy { it.id }.map { display ->
            JSONObject()
                .put("displayId", display.id)
                .put("width", display.width)
                .put("height", display.height)
                .put("densityDpi", display.densityDpi)
                .put("type", display.type)
                .put("flags", JSONArray())
                .put("isInternal", display.isInternal)
                .put("name", displayName(display.id, selectedId))
        }
        val safeCompatibility = JSONObject()
            .put("displays", JSONArray().apply { safeDisplays.forEach { put(it) } })
            .put("launchers", JSONArray())
        val viewport = projectViewport(viewportRaw)
        val width = viewport?.optInt("physicalWidth", 0)?.takeIf { it > 0 }
            ?: intValue(rawRearState, "width", "widthPx")
        val height = viewport?.optInt("physicalHeight", 0)?.takeIf { it > 0 }
            ?: intValue(rawRearState, "height", "heightPx")
        val safeRearState = JSONObject()
        selectedId?.let { safeRearState.put("selectedId", it) }
        width?.let { safeRearState.put("width", it) }
        height?.let { safeRearState.put("height", it) }
        safeRearState.put("displays", JSONArray().apply { safeDisplays.forEach { put(it) } })
        safeRearState.put("launchers", JSONArray())
        val rearSnapshot = JSONObject()
            .put("rearDisplayState", safeRearState)
            .put("rearPhysicalDisplayId", JSONObject.NULL)
            .put("rearCastViewport", viewport ?: JSONObject.NULL)

        val syntheticDisplays = safeDisplays.joinToString("\n") { item ->
            "Display ${item.getInt("displayId")}: type=${item.opt("type")}, " +
                "name=${item.getString("name")}, ${item.getInt("width")} x ${item.getInt("height")}, " +
                "density ${item.getInt("densityDpi")}"
        }
        val syntheticWindow = viewport?.let { safeViewport ->
            val id = selectedId ?: return@let ""
            "Display $id rear window bounds ${safeViewport.optInt("left")},${safeViewport.optInt("top")}-" +
                "${safeViewport.optInt("right")},${safeViewport.optInt("bottom")}"
        }.orEmpty()
        val touchDevices = readTouchDevices(inputDump, geteventDump)
        val syntheticInputs = touchDevices.mapIndexed { index, device ->
            val name = safeTouchName(index)
            buildString {
                append("Device ").append(index).append(": ").append(name)
                device.associatedDisplayId?.let { append("\n  Viewport INTERNAL: displayId=").append(it) }
            }
        }.joinToString("\n")
        val syntheticGetevent = touchDevices.mapIndexed { index, device ->
            buildString {
                append("add device ").append(index).append(": /dev/input/event").append(index)
                append("\n name: \"").append(safeTouchName(index)).append('\"')
                append("\n ABS_MT_POSITION_X min 0, max ").append(device.maxX)
                append("\n ABS_MT_POSITION_Y min 0, max ").append(device.maxY)
                if (device.direct) append("\n INPUT_PROP_DIRECT")
            }
        }.joinToString("\n")

        return Result(
            compatibilityJson = safeCompatibility.toString(2),
            rearStateJson = rearSnapshot.toString(2),
            viewportJson = viewport?.toString(2),
            displayText = syntheticDisplays,
            windowText = syntheticWindow,
            inputText = syntheticInputs,
            geteventText = syntheticGetevent,
        )
    }

    fun hasDisplayInventory(compatibilityRaw: String?, rearStateRaw: String?): Boolean =
        readDisplays(parseObject(compatibilityRaw)).isNotEmpty() ||
            readDisplays(parseObject(rearStateRaw)).isNotEmpty()

    fun sessionSnapshot(bridge: LabPrivilegedBridge): String {
        val compatibilityRaw = bridge.getCompatibilityDiagnosticsRaw()
        val projection = project(
            compatibilityRaw = compatibilityRaw,
            rearStateRaw = bridge.getRearDisplayStateRaw(),
            viewportRaw = bridge.getRearCastViewportRaw(),
        )
        val rearSnapshot = JSONObject(projection.rearStateJson)
        val safeCompatibility = JSONObject(projection.compatibilityJson)
        val safeService = CompatibilityDiagnosticsExport.projectForLabSession(parseObject(compatibilityRaw))
        for (key in arrayOf("display", "virtualCast", "inputProxy", "events")) {
            if (safeService.has(key)) safeCompatibility.put(key, safeService.get(key))
        }
        return JSONObject()
            .put("compatibilityDiagnostics", safeCompatibility)
            .put("rearDisplayState", rearSnapshot.opt("rearDisplayState"))
            .put("rearCastViewport", rearSnapshot.opt("rearCastViewport"))
            .toString(2)
    }

    private fun parseObject(raw: String?): JSONObject = runCatching {
        val value = JSONTokener(raw?.trim().orEmpty()).nextValue()
        value as? JSONObject ?: JSONObject()
    }.getOrDefault(JSONObject())

    private fun readDisplays(source: JSONObject): List<Display> {
        val rows = source.optJSONArray("displays") ?: source.optJSONObject("display")?.optJSONArray("displays")
            ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = intValue(row, "displayId", "id")?.takeIf { it >= 0 } ?: return@mapNotNull null
            val width = intValue(row, "width", "logicalWidth", "widthPx")?.takeIf { it in 1..20_000 }
                ?: return@mapNotNull null
            val height = intValue(row, "height", "logicalHeight", "heightPx")?.takeIf { it in 1..20_000 }
                ?: return@mapNotNull null
            val density = intValue(row, "densityDpi", "density")?.takeIf { it in 1..1_000 } ?: 0
            val rawType = row.opt("type")
            val type: Any = when (rawType) {
                is Number -> rawType.toInt()
                is String -> when (rawType.uppercase()) {
                    "INTERNAL", "BUILT_IN", "BUILT-IN" -> "INTERNAL"
                    "EXTERNAL" -> "EXTERNAL"
                    "VIRTUAL" -> "VIRTUAL"
                    else -> "UNKNOWN"
                }
                else -> "UNKNOWN"
            }
            val explicitInternal = row.opt("isInternal") as? Boolean
            val internal = when (type) {
                is Number -> type.toInt() == 1
                else -> type == "INTERNAL"
            }
            Display(id, width, height, density, type, explicitInternal ?: internal)
        }
    }

    private fun readDumpsysDisplays(raw: String?): List<Display> {
        if (raw.isNullOrBlank()) return emptyList()
        val starts = Regex("(?m)^\\s*Display\\s+(\\d+)\\b[^\\n]*").findAll(raw).toList()
        return starts.mapIndexedNotNull { index, match ->
            val end = starts.getOrNull(index + 1)?.range?.first ?: raw.length
            val block = raw.substring(match.range.first, end)
            val headerId = match.groupValues[1].toIntOrNull() ?: return@mapIndexedNotNull null
            val fields = block.lineSequence().mapNotNull { line -> displayFields(line, headerId) }
                .firstOrNull() ?: return@mapIndexedNotNull null
            val id = fields.firstNotNullOfOrNull { field ->
                Regex("(?i)^displayId\\s+(\\d+)$").matchEntire(field.trim())?.groupValues?.get(1)?.toIntOrNull()
            } ?: headerId
            val size = fields.firstNotNullOfOrNull { field ->
                Regex("(?i)^real\\s+(\\d{2,5})\\s*x\\s*(\\d{2,5})$").matchEntire(field.trim())
            } ?: fields.firstNotNullOfOrNull { field ->
                Regex("^(\\d{2,5})\\s*x\\s*(\\d{2,5})$").matchEntire(field.trim())
            }
                ?: return@mapIndexedNotNull null
            val width = size.groupValues[1].toIntOrNull()?.takeIf { it in 1..20_000 } ?: return@mapIndexedNotNull null
            val height = size.groupValues[2].toIntOrNull()?.takeIf { it in 1..20_000 } ?: return@mapIndexedNotNull null
            val density = fields.firstNotNullOfOrNull { field ->
                Regex("(?i)^(?:density|logicalDensityDpi)[=: ]+([0-9]{2,4})(?:\\s+\\(.*\\)\\s*dpi)?$")
                    .matchEntire(field.trim())?.groupValues?.get(1)?.toIntOrNull()
            }?.takeIf { it in 1..1_000 } ?: 0
            val type = fields.firstNotNullOfOrNull { field ->
                Regex("(?i)^type[=: ]+(INTERNAL|EXTERNAL|VIRTUAL|BUILT_IN|BUILT-IN)$")
                    .matchEntire(field.trim())?.groupValues?.get(1)?.uppercase()
            }?.let {
                    if (it == "BUILT_IN" || it == "BUILT-IN") "INTERNAL" else it
                } ?: "UNKNOWN"
            Display(id, width, height, density, type, type == "INTERNAL")
        }
    }

    private fun displayFields(block: String, headerId: Int): List<String>? {
        val assignment = DUMPSYS_DISPLAY_INFO_ASSIGNMENT.find(block) ?: return null
        val lineHeaderId = assignment.groupValues[1].toIntOrNull()
        if (lineHeaderId != null && lineHeaderId != headerId) return null
        val fields = mutableListOf<String>()
        val openingQuote = assignment.range.last + 1
        if (block.getOrNull(openingQuote) != '"') return null
        val nameEnd = findDisplayNameEnd(block, openingQuote, headerId) ?: return null
        val fieldStart = nameEnd + 1
        var segmentStart = fieldStart
        var braceDepth = 1
        var bracketDepth = 0
        var parenthesisDepth = 0
        var inQuotes = false
        var index = fieldStart
        while (index < block.length) {
            val char = block[index]
            if (inQuotes) {
                if (char == '\\') {
                    index += 2
                    continue
                }
                if (char == '"') inQuotes = false
                index++
                continue
            }
            when (char) {
                '"' -> inQuotes = true
                '{' -> braceDepth++
                '}' -> {
                    braceDepth--
                    if (braceDepth < 0) return null
                    if (braceDepth == 0) {
                        if (bracketDepth != 0 || parenthesisDepth != 0) return null
                        fields += block.substring(segmentStart, index).trim()
                        return fields
                    }
                }
                '[' -> bracketDepth++
                ']' -> {
                    bracketDepth--
                    if (bracketDepth < 0) return null
                }
                '(' -> parenthesisDepth++
                ')' -> {
                    parenthesisDepth--
                    if (parenthesisDepth < 0) return null
                }
                ',' -> if (braceDepth == 1 && bracketDepth == 0 && parenthesisDepth == 0) {
                    fields += block.substring(segmentStart, index).trim()
                    segmentStart = index + 1
                }
            }
            index++
        }
        return null
    }

    private fun findDisplayNameEnd(block: String, openingQuote: Int, displayId: Int): Int? {
        val delimiter = "\", displayId $displayId,"
        var match: Int? = null
        var index = openingQuote + 1
        while (index < block.length) {
            if (block[index] == '\\') {
                index += 2
                continue
            }
            if (block.startsWith(delimiter, index)) {
                if (match != null) return null
                match = index
                index += delimiter.length
            } else {
                index++
            }
        }
        return match
    }

    private fun projectViewport(raw: String?): JSONObject? {
        val source = parseObject(raw)
        val width = intValue(source, "physicalWidth", "widthPx", "width")?.takeIf { it in 1..20_000 }
            ?: return null
        val height = intValue(source, "physicalHeight", "heightPx", "height")?.takeIf { it in 1..20_000 }
            ?: return null
        val top = intValue(source, "top")?.takeIf { it in 0..height } ?: 0
        val bottom = intValue(source, "bottom")?.takeIf { it in top..height } ?: height
        val left = intValue(source, "left")?.takeIf { it in 0..width } ?: 0
        val right = intValue(source, "right")?.takeIf { it in left..width } ?: width
        val density = intValue(source, "density")?.takeIf { it in 1..1_000 } ?: 0
        val rotation = intValue(source, "rotation")?.takeIf { it in 0..3 } ?: 0
        val bufferWidth = intValue(source, "bufferWidth")?.takeIf { it in 1..width } ?: right - left
        val bufferHeight = intValue(source, "bufferHeight")?.takeIf { it in 1..height } ?: bottom - top
        return JSONObject()
            .put("physicalWidth", width)
            .put("physicalHeight", height)
            .put("rotation", rotation)
            .put("density", density)
            .put("left", left)
            .put("top", top)
            .put("right", right)
            .put("bottom", bottom)
            .put("width", right - left)
            .put("height", bottom - top)
            .put("bufferWidth", bufferWidth)
            .put("bufferHeight", bufferHeight)
    }

    private fun readTouchDevices(inputDump: String?, geteventDump: String?): List<TouchDevice> {
        if (geteventDump.isNullOrBlank()) return emptyList()
        val blocks = Regex("(?m)^\\s*add device\\s+\\d+:[^\\n]*(?:\\n|$)").findAll(geteventDump).toList()
        val inputBlocks = inputDump.orEmpty().let { raw ->
            val starts = Regex("(?m)^\\s*Device\\s+\\d+:").findAll(raw).toList()
            starts.mapIndexed { index, start ->
                val end = starts.getOrNull(index + 1)?.range?.first ?: raw.length
                raw.substring(start.range.first, end)
            }
        }
        return blocks.mapIndexedNotNull { index, start ->
            val end = blocks.getOrNull(index + 1)?.range?.first ?: geteventDump.length
            val block = geteventDump.substring(start.range.first, end)
            val name = Regex("(?m)^\\s*name:\\s*[\"']?([^\\r\\n\"']+)")
                .find(block)?.groupValues?.get(1)?.trim().orEmpty()
            val x = Regex("(?m)ABS_MT_POSITION_X.*?max\\s+(\\d+)").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val y = Regex("(?m)ABS_MT_POSITION_Y.*?max\\s+(\\d+)").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val direct = block.contains("INPUT_PROP_DIRECT", ignoreCase = true)
            if (name.isBlank() || !direct && (x <= 0 || y <= 0)) return@mapIndexedNotNull null
            val matchingDisplays = inputBlocks.mapNotNull { inputBlock ->
                val deviceName = Regex("(?m)^\\s*Device\\s+\\d+:\\s*([^\\r\\n]+)")
                    .find(inputBlock)?.groupValues?.get(1)?.trim()
                if (deviceName != name) return@mapNotNull null
                Regex("(?i)Viewport\\s+(INTERNAL|EXTERNAL|VIRTUAL):\\s*displayId=(\\d+)")
                    .find(inputBlock)?.groupValues?.get(2)?.toIntOrNull()
            }.toSet()
            TouchDevice(x, y, direct, matchingDisplays.singleOrNull())
        }
    }

    private fun intValue(source: JSONObject, vararg keys: String): Int? {
        for (key in keys) {
            val value = source.opt(key)
            if (value is Number) return value.toInt()
        }
        return null
    }

    private fun displayName(id: Int, selectedId: Int?): String = when {
        id == selectedId -> "Rear display"
        id == 0 -> "Main display"
        else -> "Display $id"
    }

    private fun safeTouchName(index: Int) = "Touch device $index"

}
