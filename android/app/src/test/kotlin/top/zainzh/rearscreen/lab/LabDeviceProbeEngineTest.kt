package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import java.util.zip.ZipFile

class LabDeviceProbeEngineTest {
    @Test fun emptyDisplayInfoDoesNotProduceDisplayInventory() {
        val projected = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = "Display 2:\n    mBaseDisplayInfo=DisplayInfo{}",
        )

        assertEquals(0, JSONObject(projected.compatibilityJson).getJSONArray("displays").length())
    }

    @Test fun dumpsysFallbackUsesDisplayInfoGeometryAndIgnoresAspectRatioInDisplayName() {
        val projected = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = """Display 2:
                mPrimaryDisplayDevice=Rear DisplayInfo{"fake", displayId 2, real 1920 x 1080, type EXTERNAL, density 120}
                mPrimaryDisplayDevice=Rear mBaseDisplayInfo=DisplayInfo{"fake field", displayId 2, real 1280 x 720, type EXTERNAL, density 160}
                mBaseDisplayInfo = DisplayInfo{"Rear 16 x 9, displayId 9, type EXTERNAL, density 120", displayId 2, displayGroupId 0, real 976 x 596, largest app 1000 x 1000, modes [{id=1, width=976, height=596}], type INTERNAL, uniqueId "local:private", app 976 x 596, density 450 (1.0 x 1.0) dpi}
            """.trimIndent(),
        )
        val display = JSONObject(projected.compatibilityJson).getJSONArray("displays").getJSONObject(0)
        assertEquals(2, display.getInt("displayId"))
        assertEquals(976, display.getInt("width"))
        assertEquals(596, display.getInt("height"))
        assertEquals(450, display.getInt("densityDpi"))
        assertEquals("INTERNAL", display.getString("type"))
        assertFalse(projected.compatibilityJson.contains("Rear 16 x 9"))

        val displayNameOnly = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = "Display 2: mPrimaryDisplayDevice=Rear DisplayInfo{\"fake\", displayId 2, real 1920 x 1080, type EXTERNAL, density 120}",
        )
        assertEquals(0, JSONObject(displayNameOnly.compatibilityJson).getJSONArray("displays").length())

        val overrideDisplay = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = "Display 2:\n  mOverrideDisplayInfo = DisplayInfo{\"Rear\", displayId 2, real 976 x 596, type INTERNAL, density 450}",
        )
        val override = JSONObject(overrideDisplay.compatibilityJson).getJSONArray("displays").getJSONObject(0)
        assertEquals(976, override.getInt("width"))
        assertEquals("INTERNAL", override.getString("type"))

        val baseAndBrokenOverride = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = """Display 2:
                mBaseDisplayInfo=DisplayInfo{"Rear 16 x 9", displayId 2, real 976 x 596, type INTERNAL, density 450}
                mOverrideDisplayInfo=DisplayInfo{"unclosed override, displayId 2, real 1200 x 2000, type EXTERNAL, density 120}
            """.trimIndent(),
        )
        val retainedDisplay = JSONObject(baseAndBrokenOverride.compatibilityJson)
            .getJSONArray("displays").getJSONObject(0)
        assertEquals(1, JSONObject(baseAndBrokenOverride.compatibilityJson).getJSONArray("displays").length())
        assertEquals(976, retainedDisplay.getInt("width"))
        assertEquals(450, retainedDisplay.getInt("densityDpi"))

        val escapedName = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = """Display 2: mBaseDisplayInfo=DisplayInfo{"Rear \"panel\" 16 x 9, type EXTERNAL, density 120", displayId 2, type INTERNAL, real 976 x 596, density 450}""",
        )
        assertEquals(976, JSONObject(escapedName.compatibilityJson).getJSONArray("displays")
            .getJSONObject(0).getInt("width"))

        val unescapedQuoteInName = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = """Display 2: mBaseDisplayInfo=DisplayInfo{"Rear "panel", type EXTERNAL, density 120", displayId 2, real 976 x 596, type INTERNAL, density 450}""",
        )
        val actualFields = JSONObject(unescapedQuoteInName.compatibilityJson).getJSONArray("displays").getJSONObject(0)
        assertEquals(976, actualFields.getInt("width"))
        assertEquals(450, actualFields.getInt("densityDpi"))
        assertEquals("INTERNAL", actualFields.getString("type"))

        val nameOnly = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = "Display 2: name=Rear 16 x 9",
        )
        assertEquals(0, JSONObject(nameOnly.compatibilityJson).getJSONArray("displays").length())

        val unstructuredFields = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = "Display 2: name=Rear 1920 x 1080, type EXTERNAL, density 120",
        )
        assertEquals(0, JSONObject(unstructuredFields.compatibilityJson).getJSONArray("displays").length())

        val unclosedName = LabDeviceSnapshotProjection.project(
            compatibilityRaw = "{}",
            rearStateRaw = "{}",
            viewportRaw = null,
            displayDump = "Display 2: mBaseDisplayInfo=DisplayInfo{\"Rear 16 x 9, type EXTERNAL, real 976 x 596, density 450}",
        )
        assertEquals(0, JSONObject(unclosedName.compatibilityJson).getJSONArray("displays").length())
    }

    @Test fun capturesAndRedactsMeasurementsThenProducesPythonV1Bundle() {
        val bridge = FakeBridge(connected = true)
        var now = 1_800_000_000_000L
        val engine = LabDeviceProbeEngine(
            bridge, { now++ }, { sampleMetadata() },
            LabReleaseIsolationProvider { LabReleaseIsolationState(installed = true, isolated = true, wasEnabledBefore = true, mode = "PM_DISABLE_USER") },
            LabActiveOverridesProvider { listOf(LabOverrideEntry("display", "candidate", "rear-1")) }
        )

        val draft = engine.capture()
        val allText = draft.entries.joinToString("\n") { it.content.toString(Charsets.UTF_8) }
        assertEquals(8, draft.entries.count { it.path.startsWith("snapshots/") })
        listOf(
            "PRIVATE_DISPLAY_NAME", "PRIVATE_UNIQUE_DISPLAY", "com.private.launcher/.HomeActivity",
            "com.thirdparty.app/.PrivateActivity", "private message", "clipboard secret", "RAW_DUMPSYS_SECRET",
            "/dev/input/event77", "Xiaomi_Private_Touch_Name", "private window owner",
        ).forEach { assertFalse("Unexpected source value: $it", allText.contains(it)) }
        assertEquals(listOf("dumpsys input", "getevent -pl"), bridge.commands)

        val output = Files.createTempFile("lab-device-probe", ".zip").toFile()
        val packager = LabBundlePackager()
        val preview = packager.preview(draft)
        packager.writeZip(draft, draft.entries.map { it.path }.toSet(), output)
        val repo = findRepositoryRoot()
        val validation = ProcessBuilder("python3", "tools/validate_lab_bundle.py", output.absolutePath)
            .directory(repo).redirectErrorStream(true).start()
        val message = validation.inputStream.bufferedReader().readText()
        assertEquals(message, 0, validation.waitFor())
        ZipFile(output).use { zip ->
            val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText()
            val manifestJson = JSONObject(manifest)
            assertEquals("DEVICE_PROBE", manifestJson.getString("captureMode"))
            assertTrue(manifestJson.has("activeOverrides"))
            val compatibility = JSONObject(zip.getInputStream(zip.getEntry("snapshots/compatibility_raw.json")).bufferedReader().readText())
            assertEquals(0, compatibility.getJSONArray("launchers").length())
            val wifi = (0 until compatibility.getJSONArray("displays").length())
                .map { compatibility.getJSONArray("displays").getJSONObject(it) }
                .single { it.getInt("displayId") == 3 }
            assertEquals(3, wifi.getInt("type"))
            val viewport = JSONObject(zip.getInputStream(zip.getEntry("snapshots/camera_cutout_geometry.json")).bufferedReader().readText())
                .getJSONObject("rearCastViewport")
            assertEquals(976, viewport.getInt("physicalWidth"))
            assertEquals(596, viewport.getInt("physicalHeight"))
            assertEquals(28, viewport.getInt("top"))
            val input = zip.getInputStream(zip.getEntry("snapshots/dumpsys_input.txt")).bufferedReader().readText()
            val devices = zip.getInputStream(zip.getEntry("snapshots/input_devices_getevent.txt")).bufferedReader().readText()
            assertTrue(input.contains("Device 0: Touch device 0\n  Viewport INTERNAL: displayId=2"))
            assertTrue(input.contains("Device 1: Touch device 1\n  Viewport INTERNAL: displayId=0"))
            assertTrue(devices.contains("event0"))
            assertTrue(devices.contains("ABS_MT_POSITION_X"))
            preview.entries.filter { it.selected }.forEach { entry ->
                val exported = zip.getInputStream(zip.getEntry(entry.path)).bufferedReader().readText()
                assertEquals("Preview and ZIP must show the same filtered bytes for ${entry.path}", entry.textPreview, exported)
            }
        }
        output.delete()
    }

    @Test fun recordsDisconnectedAndPartialProbeFailuresAndPreviewsOptionalSelection() {
        val bridge = FakeBridge(connected = false)
        val draft = LabDeviceProbeEngine(bridge, { 1_800_000_000_000L }, { sampleMetadata() }).capture()
        assertTrue(draft.knownGaps.any { it.probe == "privileged_connection" })
        assertTrue(draft.knownGaps.any { it.probe == "dumpsys_display" && it.reason == "privilege_disconnected" })
        assertEquals(0, bridge.commands.size)

        val withOptional = draft.copy(entries = draft.entries + LabBundleEntry(
            "attachments/screenshot.png", byteArrayOf(1, 2, 3), "attachment", optional = true
        ))
        val preview = LabBundlePackager().preview(withOptional)
        assertFalse(preview.entries.last().selected)
        assertTrue(preview.entries.last().optional)
        assertTrue(preview.knownGaps.isNotEmpty())

        val partial = LabDeviceProbeEngine(FakeBridge(connected = true, emptyProbe = "dumpsys input"), { 10L }, { sampleMetadata() }).capture()
        assertTrue(partial.knownGaps.any { it.probe == "dumpsys_input" && it.reason == "empty_result" })
    }

    private fun findRepositoryRoot(): File {
        var current = File(System.getProperty("user.dir"))
        while (current != null && !File(current, "tools/validate_lab_bundle.py").exists()) current = current.parentFile
        return requireNotNull(current)
    }

    private fun sampleMetadata() = LabProbeMetadata(
        LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0-compat.3", 40003, "compatibility", "mrss-compat"),
        LabDeviceMetadata("Xiaomi", "Xiaomi", "Model-X", "device-x", "Model-X", 36, "16", "OS1", "OS1.0", "a".repeat(64))
    )

    private class FakeBridge(
        private val connected: Boolean,
        private val emptyProbe: String? = null
    ) : LabPrivilegedBridge {
        val commands = mutableListOf<String>()
        override fun isConnected() = connected
        override fun getCompatibilityDiagnosticsRaw() = """{
            "displays":[
                {"displayId":0,"width":1200,"height":2608,"densityDpi":480,"type":1,"isInternal":true,"name":"Main Panel"},
                {"displayId":2,"width":976,"height":596,"densityDpi":450,"type":1,"isInternal":true,"name":"PRIVATE_DISPLAY_NAME","uniqueId":"PRIVATE_UNIQUE_DISPLAY"},
                {"displayId":3,"width":1280,"height":720,"densityDpi":240,"type":3,"isInternal":false,"name":"WiFi target"}
            ],
            "launchers":["com.private.launcher/.HomeActivity"],
            "thirdPartyComponents":["com.thirdparty.app/.PrivateActivity"],
            "android.text":"private message","ClipData":"clipboard secret","note":"RAW_DUMPSYS_SECRET"
        }"""
        override fun getRearDisplayStateRaw() = """{
            "selectedId":2,"width":976,"height":596,
            "displays":[{"id":2,"width":976,"height":596,"density":450,"type":1,"isInternal":true,"name":"PRIVATE_DISPLAY_NAME","uniqueId":"PRIVATE_UNIQUE_DISPLAY"}],
            "launcher":"com.private.launcher/.HomeActivity"
        }"""
        override fun getRearPhysicalDisplayId() = "PRIVATE_PHYSICAL_DISPLAY_ID"
        override fun getRearCastViewportRaw() = """{
            "physicalWidth":976,"physicalHeight":596,"rotation":0,"density":450,
            "left":0,"top":28,"right":976,"bottom":596,"bufferWidth":976,"bufferHeight":568,
            "displayName":"PRIVATE_DISPLAY_NAME","uniqueId":"PRIVATE_UNIQUE_DISPLAY"
        }"""
        override fun runShellReadOnly(command: String): String? {
            commands += command
            if (command == emptyProbe) return "   "
            return when (command) {
                "dumpsys display" -> """Display 2: RAW_DUMPSYS_SECRET name=PRIVATE_DISPLAY_NAME 16 x 9
                    mBaseDisplayInfo=DisplayInfo{"PRIVATE_DISPLAY_NAME 16 x 9", 2, 976 x 596, density 450}
                """.trimIndent()
                "dumpsys window displays" -> "private window owner"
                "dumpsys input" -> """Device 5: Main Touch
  Viewport INTERNAL: displayId=0
Device 11: Xiaomi_Private_Touch_Name
  Viewport INTERNAL: displayId=2
"""
                "getevent -pl" -> """add device 11: /dev/input/event77
 name: "Xiaomi_Private_Touch_Name"
 ABS_MT_POSITION_X min 0, max 119999
 ABS_MT_POSITION_Y min 0, max 71999
 INPUT_PROP_DIRECT
add device 5: /dev/input/event9
 name: "Main Touch"
 ABS_MT_POSITION_X min 0, max 239999
 ABS_MT_POSITION_Y min 0, max 71999
 INPUT_PROP_DIRECT
"""
                else -> "com.example.launcher/.HomeActivity"
            }
        }
    }
}
