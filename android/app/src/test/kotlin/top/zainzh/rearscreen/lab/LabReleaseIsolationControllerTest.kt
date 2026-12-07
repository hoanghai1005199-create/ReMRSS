package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class LabReleaseIsolationControllerTest {
    @Test fun missingFormalReleaseHasNoIsolationControlsOrConflictWarning() {
        val executor = FakeExecutor(connected = false)
        val controller = LabReleaseIsolationController(
            FormalReleasePackageInspector { FormalReleasePackageState.NOT_INSTALLED }, executor
        )

        val snapshot = controller.refresh()

        assertEquals("top.zainzh.rearscreen", snapshot.formalPackageName)
        assertFalse(snapshot.installed)
        assertFalse(snapshot.formalEnabled)
        assertFalse(snapshot.isolated)
        assertEquals("NONE", snapshot.mode)
        assertFalse(snapshot.showConflictWarningBanner)
        assertFalse(snapshot.canToggleIsolation)
        assertFalse(controller.enableIsolation(confirmed = true).isolated)
        assertEquals(0, executor.commands.size)
    }

    @Test fun enabledFormalReleaseWithoutPrivilegeShowsWarningAndNeverRunsCommands() {
        val executor = FakeExecutor(connected = false)
        val controller = controller(FormalReleasePackageState.ENABLED, executor)

        val snapshot = controller.refresh()
        val refused = controller.enableIsolation(confirmed = true)

        assertTrue(snapshot.installed)
        assertTrue(snapshot.formalEnabled)
        assertEquals("CONFLICT_WARN_ONLY", snapshot.mode)
        assertTrue(snapshot.showConflictWarningBanner)
        assertFalse(snapshot.showPersistentRestoreBanner)
        assertFalse(snapshot.canToggleIsolation)
        assertFalse(refused.isolated)
        assertEquals("CONFLICT_WARN_ONLY", refused.mode)
        assertTrue(refused.showConflictWarningBanner)
        assertEquals(0, executor.commands.size)
    }

    @Test fun manuallyDisabledFormalReleaseIsNotClaimedOrChangedByLabIsolation() {
        val executor = FakeExecutor(connected = true)
        val controller = controller(FormalReleasePackageState.DISABLED, executor)

        val snapshot = controller.enableIsolation(confirmed = true)

        assertTrue(snapshot.installed)
        assertFalse(snapshot.formalEnabled)
        assertFalse(snapshot.isolated)
        assertEquals("NONE", snapshot.mode)
        assertEquals(0, executor.commands.size)
    }

    @Test fun confirmedIsolationIsReversibleAndExportPromptTracksIsolation() {
        val executor = FakeExecutor(connected = true)
        val controller = controller(FormalReleasePackageState.ENABLED, executor)

        val unconfirmed = controller.enableIsolation(confirmed = false)
        assertFalse(unconfirmed.isolated)
        assertEquals(0, executor.commands.size)
        assertEquals("需要确认后才能隔离正式版", unconfirmed.lastError)

        val isolated = controller.enableIsolation(confirmed = true)
        assertEquals(listOf("disable"), executor.commands)
        assertTrue(isolated.isolated)
        assertEquals("PM_DISABLE_USER", isolated.mode)
        assertEquals(true, isolated.wasEnabledBefore)
        assertTrue(isolated.showPersistentRestoreBanner)
        assertTrue(controller.onBundleExported())
        assertNull(isolated.lastError)

        val restored = controller.restoreFormalRelease()
        assertEquals(listOf("disable", "enable"), executor.commands)
        assertTrue(restored.formalEnabled)
        assertFalse(restored.isolated)
        assertEquals(true, restored.restoredAfterCapture)
        assertFalse(restored.showPersistentRestoreBanner)
        assertFalse(controller.onBundleExported())
    }

    @Test fun isolationOwnershipSurvivesControllerRecreation() {
        var packageState = FormalReleasePackageState.ENABLED
        val inspector = FormalReleasePackageInspector { packageState }
        val stateStore = InMemoryFormalReleaseIsolationStateStore()
        val firstExecutor = FakeExecutor(connected = true).apply {
            onDisable = { packageState = FormalReleasePackageState.DISABLED }
        }
        LabReleaseIsolationController(inspector, firstExecutor, stateStore).enableIsolation(confirmed = true)

        val recreated = LabReleaseIsolationController(inspector, FakeExecutor(connected = true), stateStore)
        val snapshot = recreated.refresh()

        assertTrue(snapshot.isolated)
        assertEquals("PM_DISABLE_USER", snapshot.mode)
        assertTrue(snapshot.showPersistentRestoreBanner)
        assertEquals(true, snapshot.wasEnabledBefore)
    }

    @Test fun failedPackageInspectionDoesNotHideAnExistingRestoreBanner() {
        val stateStore = InMemoryFormalReleaseIsolationStateStore(
            PersistedFormalReleaseIsolation(isolated = true, wasEnabledBefore = true)
        )
        val controller = LabReleaseIsolationController(
            FormalReleasePackageInspector { throw IllegalStateException("inspection failed") },
            FakeExecutor(connected = true),
            stateStore
        )

        val snapshot = controller.refresh()

        assertTrue(snapshot.installed)
        assertTrue(snapshot.isolated)
        assertEquals("PM_DISABLE_USER", snapshot.mode)
        assertTrue(snapshot.showPersistentRestoreBanner)
        assertEquals("IllegalStateException", snapshot.lastError)
    }

    @Test fun controllerStateIsSerializedIntoSchemaV1BundleManifest() {
        val executor = FakeExecutor(connected = true)
        val controller = controller(FormalReleasePackageState.ENABLED, executor)
        controller.enableIsolation(confirmed = true)
        var now = 1_800_000_000_000L
        val engine = LabDeviceProbeEngine(
            FakeBridge(), { now++ }, { sampleMetadata() }, controller
        )

        val draft = engine.capture()
        val output = Files.createTempFile("lab-release-isolation", ".zip").toFile()
        try {
            LabBundlePackager().writeZip(draft, draft.entries.map { it.path }.toSet(), output)
            ZipFile(output).use { zip ->
                val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText())
                val releaseIsolation = manifest.getJSONObject("releaseIsolation")
                assertEquals(
                    JSONObject()
                        .put("formalPackageName", "top.zainzh.rearscreen")
                        .put("installed", true)
                        .put("isolated", true)
                        .put("wasEnabledBefore", true)
                        .put("restoredAfterCapture", JSONObject.NULL)
                        .put("mode", "PM_DISABLE_USER").toString(),
                    releaseIsolation.toString()
                )
            }
            val validation = ProcessBuilder("python3", "tools/validate_lab_bundle.py", output.absolutePath)
                .directory(findRepositoryRoot()).redirectErrorStream(true).start()
            val message = validation.inputStream.bufferedReader().readText()
            assertEquals("Schema validator output: $message", 0, validation.waitFor())
        } finally {
            output.delete()
        }
    }

    private fun controller(
        initialState: FormalReleasePackageState,
        executor: FakeExecutor
    ): LabReleaseIsolationController {
        val inspector = object : FormalReleasePackageInspector {
            var state = initialState
            override fun currentState() = state
        }
        executor.onDisable = { inspector.state = FormalReleasePackageState.DISABLED }
        executor.onEnable = { inspector.state = FormalReleasePackageState.ENABLED }
        return LabReleaseIsolationController(inspector, executor)
    }

    private fun findRepositoryRoot(): File {
        var current: File? = File(System.getProperty("user.dir") ?: ".")
        while (current != null && !File(current, "tools/validate_lab_bundle.py").exists()) current = current.parentFile
        return requireNotNull(current)
    }

    private fun sampleMetadata() = LabProbeMetadata(
        LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0-compat.3", 40003, "compatibility", "mrss-compat"),
        LabDeviceMetadata("Xiaomi", "Xiaomi", "Model-X", "device-x", "Model-X", 36, "16", "OS1", "OS1.0", "a".repeat(64))
    )

    private class FakeBridge : LabPrivilegedBridge {
        override fun isConnected() = false
        override fun getCompatibilityDiagnosticsRaw() = null
        override fun getRearDisplayStateRaw() = null
        override fun getRearPhysicalDisplayId() = null
        override fun getRearCastViewportRaw() = null
        override fun runShellReadOnly(command: String) = null
    }

    private class FakeExecutor(private val connected: Boolean) : FormalReleaseIsolationExecutor {
        val commands = mutableListOf<String>()
        var onDisable: () -> Unit = {}
        var onEnable: () -> Unit = {}
        override fun isPrivilegedConnected() = connected
        override fun disableFormalRelease(): Boolean { commands += "disable"; onDisable(); return true }
        override fun enableFormalRelease(): Boolean { commands += "enable"; onEnable(); return true }
    }
}
