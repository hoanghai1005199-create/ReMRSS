package top.zainzh.rearscreen

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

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
}
