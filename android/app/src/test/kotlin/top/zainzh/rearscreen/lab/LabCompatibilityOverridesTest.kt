package top.zainzh.rearscreen.lab

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class LabCompatibilityOverridesTest {
    @Test fun allFiveDomainsChangeTheirDecisionAndSerializeInStableOrder() {
        val backend = InMemoryLabOverrideBackend()
        val store = LabOverrideStore(backend)
        val overrides = LabCompatibilityOverrides(
            forcedRearDisplayId = 2,
            forcedTouchDevicePath = "/dev/input/event4",
            inputRoutingOverride = InputRoutingOverride.FORCE_INPUT_PROXY,
            castModeOverride = CastModeOverride.FORCE_DIRECT,
            densityCompatOverride = TriStateOverride.FORCE_ON,
            viewportOverride = ViewportOverride.FORCE_FULL_VIEWPORT,
            rotationPolicyOverride = RotationPolicyOverride.LOCK_90,
            privilegeBackendOverride = PrivilegeBackendOverride.PREFER_ROOT,
            verificationTimeoutMultiplier = 3
        )
        store.save(overrides)

        assertEquals(2, LabCompatibilityOverrides.resolveDisplayId(overrides, listOf(1, 2, 3), 1).displayId)
        assertEquals("/dev/input/event4", LabCompatibilityOverrides.resolveTouchDevicePath(overrides, listOf("/dev/input/event3", "/dev/input/event4"), "/dev/input/event3"))
        assertEquals(InputRouting.INPUT_PROXY, LabCompatibilityOverrides.resolveInputRouting(overrides, InputRouting.DIRECT_TOUCH))
        assertEquals(CastMode.DIRECT, LabCompatibilityOverrides.resolveCastMode(overrides, CastMode.VIRTUAL))
        assertTrue(LabCompatibilityOverrides.resolveDensityCompat(overrides, false))
        assertEquals(ViewportMode.FULL, LabCompatibilityOverrides.resolveViewport(overrides, ViewportMode.SAFE_AREA))
        assertEquals(1, LabCompatibilityOverrides.resolveRotation(overrides, 0, 3))
        assertEquals(PrivilegeBackendChoice.ROOT, LabCompatibilityOverrides.resolvePrivilegeBackend(overrides, PrivilegeBackendChoice.SHIZUKU, true, true))
        assertEquals(15_000L, LabCompatibilityOverrides.resolveVerificationTimeout(overrides, 5_000L))
        assertEquals(
            listOf(
                LabOverrideEntry("display", "forcedRearDisplayId", 2),
                LabOverrideEntry("input", "forcedTouchDevicePath", "/dev/input/event4"),
                LabOverrideEntry("input", "inputRoutingOverride", "FORCE_INPUT_PROXY"),
                LabOverrideEntry("cast", "castModeOverride", "FORCE_DIRECT"),
                LabOverrideEntry("cast", "densityCompatOverride", "FORCE_ON"),
                LabOverrideEntry("cast", "viewportOverride", "FORCE_FULL_VIEWPORT"),
                LabOverrideEntry("rotation", "rotationPolicyOverride", "LOCK_90"),
                LabOverrideEntry("privilege", "privilegeBackendOverride", "PREFER_ROOT"),
                LabOverrideEntry("privilege", "verificationTimeoutMultiplier", 3)
            ),
            store.activeOverrides()
        )
        assertEquals(store.activeOverrides(), StoredLabActiveOverridesProvider(store).activeOverrides())
    }

    @Test fun resetAllRestoresDefaultDecisionsAndClearsManifestOverrides() {
        val store = LabOverrideStore(InMemoryLabOverrideBackend())
        store.save(LabCompatibilityOverrides(
            forcedRearDisplayId = 2,
            forcedTouchDevicePath = "/dev/input/event4",
            inputRoutingOverride = InputRoutingOverride.FORCE_INPUT_PROXY,
            castModeOverride = CastModeOverride.FORCE_VIRTUAL,
            densityCompatOverride = TriStateOverride.FORCE_ON,
            viewportOverride = ViewportOverride.FORCE_FULL_VIEWPORT,
            rotationPolicyOverride = RotationPolicyOverride.LOCK_90,
            privilegeBackendOverride = PrivilegeBackendOverride.PREFER_ROOT,
            verificationTimeoutMultiplier = 3
        ))

        store.resetAll()
        val defaults = store.current()

        assertEquals(1, LabCompatibilityOverrides.resolveDisplayId(defaults, listOf(1, 2), 1).displayId)
        assertEquals("/dev/input/event3", LabCompatibilityOverrides.resolveTouchDevicePath(
            defaults, listOf("/dev/input/event3", "/dev/input/event4"), "/dev/input/event3"))
        assertEquals(InputRouting.DIRECT_TOUCH, LabCompatibilityOverrides.resolveInputRouting(defaults, InputRouting.DIRECT_TOUCH))
        assertEquals(CastMode.DIRECT, LabCompatibilityOverrides.resolveCastMode(defaults, CastMode.DIRECT))
        assertFalse(LabCompatibilityOverrides.resolveDensityCompat(defaults, false))
        assertEquals(ViewportMode.SAFE_AREA, LabCompatibilityOverrides.resolveViewport(defaults, ViewportMode.SAFE_AREA))
        assertEquals(2, LabCompatibilityOverrides.resolveRotation(defaults, 2, 0))
        assertEquals(PrivilegeBackendChoice.SHIZUKU, LabCompatibilityOverrides.resolvePrivilegeBackend(
            defaults, PrivilegeBackendChoice.SHIZUKU, true, true))
        assertEquals(5_000L, LabCompatibilityOverrides.resolveVerificationTimeout(defaults, 5_000L))
        assertTrue(store.activeOverrides().isEmpty())
    }

    @Test fun forcedRearDisplayIsUsedOnlyWhenPresentAndReportsWhy() {
        val overrides = LabCompatibilityOverrides(forcedRearDisplayId = 2)

        val selected = LabCompatibilityOverrides.resolveDisplayId(overrides, listOf(1, 2), 1)
        val missing = LabCompatibilityOverrides.resolveDisplayId(overrides, listOf(1), 1)

        assertEquals("forced_lab_override", selected.reason)
        assertEquals(1, missing.displayId)
        assertEquals("automatic_policy", missing.reason)
    }

    @Test fun privilegeBackendOverrideRequiresBothBackendsToBeAvailable() {
        val rootOverride = LabCompatibilityOverrides(privilegeBackendOverride = PrivilegeBackendOverride.PREFER_ROOT)
        assertEquals(PrivilegeBackendChoice.ROOT, LabCompatibilityOverrides.resolvePrivilegeBackend(rootOverride, PrivilegeBackendChoice.SHIZUKU, true, true))
        assertEquals(PrivilegeBackendChoice.SHIZUKU, LabCompatibilityOverrides.resolvePrivilegeBackend(rootOverride, PrivilegeBackendChoice.SHIZUKU, false, true))
        assertEquals(PrivilegeBackendChoice.SHIZUKU, LabCompatibilityOverrides.resolvePrivilegeBackend(rootOverride, PrivilegeBackendChoice.SHIZUKU, true, false))
    }

    @Test fun isolatedMemoryBackendAndBundleManifestNeverUseFormalPreferenceNames() {
        val backend = InMemoryLabOverrideBackend()
        val store = LabOverrideStore(backend)
        store.save(LabCompatibilityOverrides(forcedRearDisplayId = 2))

        assertEquals(setOf("forcedRearDisplayId"), backend.keys())
        assertEquals("remrss_lab_overrides", SharedPreferencesLabOverrideBackend.PREFERENCES_NAME)
        assertFalse(backend.keys().any { it.startsWith("rear_") })

        val root = File("build/tmp/lab-overrides-bundle").apply { mkdirs() }
        val output = File(root, "capture.zip")
        val draft = LabBundleDraft(
            captureMode = "DEVICE_PROBE",
            timeWindow = LabTimeWindow("2026-12-07T00:00:00Z", "2026-12-07T00:00:01Z", 1),
            app = LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0", 4, "compatibility", "mrss-compat"),
            device = LabDeviceMetadata("Xiaomi", "Xiaomi", "Model-X", "device-x", "Model-X", 36, "16", "OS1", "OS1", "a".repeat(64)),
            activeOverrides = store.activeOverrides(),
            entries = listOf(LabBundleEntry("snapshots/state.txt", "ok".toByteArray(), "snapshot"))
        )
        LabBundlePackager().writeZip(draft, setOf("snapshots/state.txt"), output)
        val manifest = ZipFile(output).use { zip -> JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText()) }
        assertEquals(1, manifest.getJSONArray("activeOverrides").length())
        assertEquals("display", manifest.getJSONArray("activeOverrides").getJSONObject(0).getString("domain"))
        assertEquals(2, manifest.getJSONArray("activeOverrides").getJSONObject(0).getInt("value"))

        val defaultOutput = File(root, "capture-defaults.zip")
        LabBundlePackager().writeZip(draft.copy(activeOverrides = emptyList()), setOf("snapshots/state.txt"), defaultOutput)
        val defaultManifest = ZipFile(defaultOutput).use { zip ->
            JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText())
        }
        assertEquals(0, defaultManifest.getJSONArray("activeOverrides").length())
    }

    @Test fun defaultsAreAnEmptyActiveOverrideList() {
        val store = LabOverrideStore(InMemoryLabOverrideBackend())
        assertNull(store.current().forcedRearDisplayId)
        assertEquals(LabCompatibilityOverrides(), store.current())
        assertTrue(store.activeOverrides().isEmpty())
    }

    @Test fun parsesDiscoveredDisplayAndTouchCandidatesFromRealInventoryShapes() {
        val displayJson = """{"displays":[{"id":0,"type":1,"width":1080,"height":2400},{"id":2,"type":1,"width":800,"height":480},{"id":3,"type":0,"unique":"local:rear","width":800,"height":480}]}"""
        val displayDump = "Display 4: mDisplayInfo=DisplayInfo{displayId 4, 800 x 480}\nDisplay 0: mDisplayInfo=DisplayInfo{displayId 0}"
        val touchJson = """{"devices":[{"path":"/dev/input/event3"},{"devicePath":"/dev/input/event4"}]}"""
        val getevent = "add device 1: /dev/input/event1\n  name: \"Touch panel\"\nadd device 2: /dev/input/event7"

        assertEquals(listOf(2, 3), LabCompatibilityOverrides.parseDiscoveredDisplayCandidates(displayJson))
        assertEquals(listOf(4), LabCompatibilityOverrides.parseDiscoveredDisplayCandidates(displayDump))
        assertEquals(listOf("/dev/input/event3", "/dev/input/event4"), LabCompatibilityOverrides.parseDiscoveredTouchCandidates(touchJson))
        assertEquals(listOf("/dev/input/event1", "/dev/input/event7"), LabCompatibilityOverrides.parseDiscoveredTouchCandidates(getevent))
    }

    @Test fun shellOverridePayloadValidatesTouchAndTimeoutValues() {
        val parsed = LabShellOverrides.parse(
            """{"forcedRearDisplayId":2,"forcedTouchDevicePath":"/dev/input/event4","inputRoutingOverride":"FORCE_DIRECT_TOUCH","verificationTimeoutMultiplier":3}"""
        )

        assertEquals(2, parsed.forcedRearDisplayId)
        assertEquals("/dev/input/event4", parsed.forcedTouchDevicePath)
        assertEquals(InputRoutingOverride.FORCE_DIRECT_TOUCH, parsed.inputRoutingOverride)
        assertEquals(3, parsed.verificationTimeoutMultiplier)
        assertEquals(LabCompatibilityOverrides(), LabShellOverrides.parse("not json"))
        assertEquals(LabCompatibilityOverrides(), LabShellOverrides.parse("""{"forcedRearDisplayId":2} trailing"""))
    }
}
