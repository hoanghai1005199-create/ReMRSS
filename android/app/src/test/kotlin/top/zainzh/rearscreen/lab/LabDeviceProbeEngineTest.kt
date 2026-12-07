package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class LabDeviceProbeEngineTest {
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
        assertFalse(allText.contains("private message"))
        assertFalse(allText.contains("clipboard secret"))
        assertFalse(allText.contains("490154203237518"))
        assertFalse(allText.contains("02:11:22:33:44:55"))
        assertFalse(allText, allText.contains("SERIAL-SECRET"))
        assertFalse(allText.contains("volunteer@example.com"))
        assertFalse(allText.contains("bearer-token-secret"))
        assertFalse(allText.contains("third party purchase"))
        assertEquals("dumpsys display", bridge.commands.first())
        assertEquals("getevent -pl", bridge.commands[3])

        val output = Files.createTempFile("lab-device-probe", ".zip").toFile()
        LabBundlePackager().writeZip(draft, draft.entries.map { it.path }.toSet(), output)
        val repo = findRepositoryRoot()
        val validation = ProcessBuilder("python3", "tools/validate_lab_bundle.py", output.absolutePath)
            .directory(repo).redirectErrorStream(true).start()
        val message = validation.inputStream.bufferedReader().readText()
        assertEquals(message, 0, validation.waitFor())
        ZipFile(output).use { zip ->
            val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText()
            assertTrue(manifest.contains("\"captureMode\": \"DEVICE_PROBE\""))
            assertTrue(manifest.contains("\"activeOverrides\""))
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
        override fun getCompatibilityDiagnosticsRaw() = """{"android.text":"private message","ClipData":"clipboard secret","imei":"490154203237518","mac":"02:11:22:33:44:55","email":"volunteer@example.com","Authorization":"Bearer bearer-token-secret"}"""
        override fun getRearDisplayStateRaw() = "rear display connected"
        override fun getRearPhysicalDisplayId() = "physical-7"
        override fun getRearCastViewportRaw() = "{\"width\": 800, \"height\": 1200}"
        override fun runShellReadOnly(command: String): String? {
            commands += command
            if (command == emptyProbe) return "   "
            return when (command) {
                "dumpsys display" -> "DisplayDeviceInfo{rear display} ro.serialno=SERIAL-SECRET mac=02:11:22:33:44:55\nI/com.other.shopping.App: third party purchase\n"
                "dumpsys window displays" -> "rear window bounds 0,0-800,1200"
                "dumpsys input" -> "input device: rear touchscreen"
                "getevent -pl" -> "add device 1: rear touchscreen"
                else -> "com.example.launcher/.HomeActivity"
            }
        }
    }
}
