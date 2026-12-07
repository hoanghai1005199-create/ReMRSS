package top.zainzh.rearscreen

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.zainzh.rearscreen.lab.LabAppMetadata
import top.zainzh.rearscreen.lab.LabBundlePackager
import top.zainzh.rearscreen.lab.LabDeviceMetadata
import top.zainzh.rearscreen.lab.LabDeviceProbeEngine
import top.zainzh.rearscreen.lab.LabProbeMetadata
import top.zainzh.rearscreen.lab.LabProbeMetadataProvider
import top.zainzh.rearscreen.lab.LabPrivilegedBridge
import top.zainzh.rearscreen.lab.LabSessionCaptureEngine
import top.zainzh.rearscreen.lab.LabSessionCaptureSource
import top.zainzh.rearscreen.lab.LabSessionDiagnosticsSlice
import top.zainzh.rearscreen.lab.LabSessionLogcatFilter
import top.zainzh.rearscreen.lab.LabSessionTimer
import java.nio.file.Files
import java.nio.file.Path
import java.io.File

class DeviceFixtureReflowRegressionTest {
    @Test
    fun reflowedDeviceProfilesRemainCompatibleWithProductionPolicies() {
        val fixtureDirectory = sequenceOf(
            Path.of("tools/fixtures/device_profiles"),
            Path.of("../tools/fixtures/device_profiles"),
            Path.of("../../tools/fixtures/device_profiles"),
        ).firstOrNull(Files::isDirectory) ?: error("device profile fixtures not found")
        val fixtures = Files.list(fixtureDirectory).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") }.sorted().toList()
        }
        assertTrue("at least two device profiles are required", fixtures.size >= 2)

        fixtures.forEach { path ->
            val profile = JSONObject(Files.readString(path))
            assertEquals(1, profile.getInt("fixtureSchemaVersion"))
            val displays = profile.getJSONArray("displays")
            val candidates = (0 until displays.length()).map { index ->
                val item = displays.getJSONObject(index)
                val kind = item.opt("type")
                val type = if (kind is Number) kind.toInt() else if (kind == "INTERNAL") 1 else 2
                RearDisplayPolicy.Candidate(
                    item.getInt("displayId"), type, item.optString("name"),
                    if (item.getBoolean("isInternal")) "local:fixture-${item.getInt("displayId")}" else "external",
                    item.getInt("width"), item.getInt("height"),
                )
            }
            val rear = RearDisplayPolicy.select(candidates)
            assertNotNull("${path.fileName}: rear display selection failed", rear)
            assertTrue("${path.fileName}: selected panel is not rear-labeled", rear!!.rearLabel())

            val geometry = profile.getJSONObject("geometry")
            assertEquals(rear.width, geometry.getInt("widthPx"))
            assertEquals(rear.height, geometry.getInt("heightPx"))
            val safeTop = geometry.getInt("safeTopPx")
            val safeBottom = geometry.getInt("safeBottomPx")
            val viewport = RearCastGeometry.decode(JSONObject()
                .put("physicalWidth", geometry.getInt("widthPx"))
                .put("physicalHeight", geometry.getInt("heightPx"))
                .put("rotation", 0)
                .put("density", 450)
                .put("left", 0)
                .put("top", safeTop)
                .put("right", geometry.getInt("widthPx"))
                .put("bottom", geometry.getInt("heightPx") - safeBottom)
                .put("bufferWidth", geometry.getInt("widthPx"))
                .put("bufferHeight", geometry.getInt("heightPx") - safeTop - safeBottom)
                .toString())
            assertEquals(safeTop, viewport.top)
            assertEquals(safeBottom, viewport.physicalHeight - viewport.bottom)
            assertEquals(geometry.getInt("heightPx") - safeTop - safeBottom, viewport.height())
            val contentPoint = viewport.contentPoint(488f, (safeTop + viewport.height() / 2f), 0)
            assertEquals(488f, contentPoint[0], 0.01f)
            assertEquals(viewport.bufferHeight / 2f, contentPoint[1], 0.01f)
            val cutout = geometry.getJSONArray("cutoutBounds")
            if (cutout.length() == 4) {
                assertTrue(cutout.getInt(0) >= 0 && cutout.getInt(2) <= geometry.getInt("widthPx"))
                assertTrue(cutout.getInt(1) >= 0 && cutout.getInt(3) <= geometry.getInt("heightPx"))
            }

            val inputArray = profile.getJSONArray("inputDevices")
            val input = (0 until inputArray.length()).map { index ->
                val item = inputArray.getJSONObject(index)
                RearInputPolicy.Device().apply {
                    this.path = item.getString("eventPath")
                    name = item.getString("name")
                    xmin = 0
                    ymin = 0
                    xmax = item.getInt("absXMax")
                    ymax = item.getInt("absYMax")
                    slots = 10
                    associatedDisplay = item.optInt("associatedDisplayId", -1)
                    external = 0
                    x = item.getBoolean("isTouchscreen")
                    y = item.getBoolean("isTouchscreen")
                    slot = item.getBoolean("isTouchscreen")
                    direct = item.getBoolean("isTouchscreen")
                }
            }
            val main = candidates.firstOrNull { it.id == 0 }
            val selectedInput = RearInputPolicy.select(
                input, rear.id, rear.width, rear.height, main?.width ?: 1440, main?.height ?: 3200,
            )
            assertNotNull("${path.fileName}: input device selection failed", selectedInput)
            assertEquals("event#0", selectedInput!!.path)
        }
    }

    @Test
    fun emitRealL2BundlesForReflowWhenRequested() {
        val output = System.getenv("MRSS_FIXTURE_REFLOW_BUNDLE_DIR")?.takeIf(String::isNotBlank) ?: return
        val directory = File(output).apply { mkdirs() }
        val metadata = LabProbeMetadata(
            LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0-compat", 40000, "compatibility", "mrss-compat"),
            LabDeviceMetadata("Xiaomi", "Xiaomi", "17 Pro Max", "pudding", "17 Pro Max", 35,
                "15", "OS2.0", "OS2.0.1.0", "a".repeat(64))
        )
        val metadataProvider = LabProbeMetadataProvider { metadata }
        val bridge = FixtureLabBridge()
        val packager = LabBundlePackager()
        var now = 1_800_000_000_000L
        val probe = LabDeviceProbeEngine(bridge, { now++ }, metadataProvider).capture()
        packager.writeZip(probe, probe.entries.map { it.path }.toSet(), File(directory, "l2-probe.zip"))

        val source = object : LabSessionCaptureSource {
            private var snapshots = 0
            override fun captureStateSnapshot(): String {
                snapshots++
                return JSONObject()
                    .put("compatibilityDiagnostics", FixtureLabBridge.COMPATIBILITY_JSON)
                    .put("rearDisplayState", FixtureLabBridge.REAR_STATE_JSON)
                    .put("rearCastViewport", FixtureLabBridge.VIEWPORT_JSON)
                    .put("phase", if (snapshots == 1) "before" else "after")
                    .toString(2)
            }

            override fun readLogcat(startedAtMs: Long, endedAtMs: Long) = ""
        }
        val session = LabSessionCaptureEngine(
            source = source,
            clock = { now++ },
            timer = LabSessionTimer { _, _ -> LabSessionTimer.Cancellation {} },
            metadataProvider = metadataProvider,
            diagnosticsProvider = { _, _ -> LabSessionDiagnosticsSlice("{\"records\":[]}", emptyList()) },
            logcatFilter = LabSessionLogcatFilter(),
        )
        session.start()
        val completed = session.stop("USER_STOP")
        val requiredPaths = completed.draft.entries.filterNot { it.optional }.map { it.path }.toSet()
        packager.writeZip(completed.draft, requiredPaths, File(directory, "l2-session.zip"))
    }

    private class FixtureLabBridge : LabPrivilegedBridge {
        override fun isConnected() = true
        override fun getCompatibilityDiagnosticsRaw() = COMPATIBILITY_JSON
        override fun getRearDisplayStateRaw() = REAR_STATE_JSON
        override fun getRearPhysicalDisplayId() = "1"
        override fun getRearCastViewportRaw() = VIEWPORT_JSON
        override fun runShellReadOnly(command: String) = when (command) {
            "dumpsys display" -> "Display 0: type=INTERNAL, name=Main, 1200 x 2608, density 480\n" +
                "Display 1: type=INTERNAL, name=Rear display, 976 x 596, density 450"
            "dumpsys window displays" -> "Display 1 rear window bounds 0,28-976,596"
            "dumpsys input" -> "Device 8: Xiaomi_Touch_Input_1\n  Viewport INTERNAL: displayId=1"
            "getevent -pl" -> "add device 8: /dev/input/event8\n name: \"Xiaomi_Touch_Input_1\"\n" +
                " ABS_MT_POSITION_X min 0, max 119999\n ABS_MT_POSITION_Y min 0, max 71999\n INPUT_PROP_DIRECT"
            else -> "com.example.launcher/.MainActivity"
        }

        companion object {
            const val COMPATIBILITY_JSON = """{"displays":[{"displayId":0,"width":1200,"height":2608,"densityDpi":480,"type":1,"isInternal":true,"name":"Main"},{"displayId":1,"width":976,"height":596,"densityDpi":450,"type":1,"isInternal":true,"name":"Rear display"}]}"""
            const val REAR_STATE_JSON = """{"selectedId":1,"width":976,"height":596,"displays":[{"id":1,"width":976,"height":596,"density":450,"type":1,"flags":0,"name":"Rear display"}]}"""
            const val VIEWPORT_JSON = """{"physicalWidth":976,"physicalHeight":596,"rotation":0,"density":450,"left":0,"top":28,"right":976,"bottom":596,"width":976,"height":568,"bufferWidth":976,"bufferHeight":568}"""
        }
    }
}
