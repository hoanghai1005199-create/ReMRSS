package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class LabSessionCaptureEngineTest {
    @Test
    fun filtersLogcatByWindowAndRearScreenRelevanceThenRedactsSensitiveFields() {
        val filter = LabSessionLogcatFilter()
        val result = filter.filter(
            """
                1800000000.100  123  123 I ReMRSS: rear display connected token=secret-token
                1800000000.125  126  126 top.zainzh.rearscreen.compat I Activity: rear route ready
                1800000000.150  321  321 E com.example.shopping: private purchase history
                1800000000.200  124  124 W DisplayManager: display state=ON IMEI=123456789012345 MAC=02:11:22:33:44:55
                1800000001.100  125  125 I ReMRSS: android.text='private notification body' token=secret-token
            """.trimIndent(),
            startedAtMs = 1_800_000_000_000L,
            endedAtMs = 1_800_000_000_500L
        )

        assertTrue(result.text.contains("rear display connected"))
        assertTrue(result.text.contains("REDACTED_CREDENTIAL"))
        assertTrue(result.text.contains("rear route ready"))
        assertTrue(result.text.contains("display state=ON"))
        assertFalse(result.text.contains("private purchase history"))
        assertFalse(result.text.contains("private notification body"))
        assertFalse(result.text.contains("123456789012345"))
        assertFalse(result.text.contains("02:11:22:33:44:55"))
        assertEquals(1, result.droppedThirdPartyLines)
        assertEquals(1, result.droppedOutsideWindowLines)
    }

    @Test
    fun explicitStartStopBuildsTimeWindowSnapshotAndCorrelatedDiagnosticsBundle() {
        var now = 1_800_000_000_000L
        var scheduledStop: (() -> Unit)? = null
        val source = FakeCaptureSource().apply { logcatText = "1800000000.100 1 1 E ReMRSS: failure" }
        val engine = engine(
            source = source,
            clock = { now },
            timer = LabSessionTimer { _, callback -> scheduledStop = callback; LabSessionTimer.Cancellation {} },
            diagnostics = { start, end ->
                assertEquals(1_800_000_000_000L, start)
                assertEquals(1_800_000_000_500L, end)
                LabSessionDiagnosticsSlice("{\"records\":[{\"operationId\":\"op-1\"}]}", listOf("op-1", "op-1"))
            },
            releaseIsolationProvider = LabReleaseIsolationProvider {
                LabReleaseIsolationState(installed = true, isolated = true, wasEnabledBefore = true, mode = "PM_DISABLE_USER")
            },
            activeOverridesProvider = LabActiveOverridesProvider {
                listOf(LabOverrideEntry("display", "candidate", "rear-1"))
            }
        )
        assertTrue(engine.state() is LabSessionCaptureState.IDLE)
        val recording = engine.start()
        assertTrue(recording is LabSessionCaptureState.RECORDING)
        assertEquals(1, source.beforeSnapshotCalls)
        now += 500
        val completed = engine.stop("USER_STOP") as LabSessionCaptureState.COMPLETED

        assertEquals("before state", completed.draft.entries.single { it.path == "snapshots/before_state.json" }.content.toString(Charsets.UTF_8))
        assertEquals("after state", completed.draft.entries.single { it.path == "snapshots/after_state.json" }.content.toString(Charsets.UTF_8))
        assertEquals(listOf("op-1"), completed.draft.correlatedOperationIds)
        assertTrue(completed.draft.releaseIsolation.isolated)
        assertEquals("rear-1", completed.draft.activeOverrides.single().value)
        assertEquals("USER_STOP", completed.draft.timeWindow.stopReason)
        assertFalse(completed.draft.timeWindow.autoStopped)
        assertEquals(1_800_000_000_500L, completed.draft.timeWindow.durationMs + 1_800_000_000_000L)
        assertNotNull(scheduledStop)
    }

    @Test
    fun timerAutomaticallyStopsAtThreeMinutesAndMarksTimeoutReason() {
        var now = 1_800_000_000_000L
        var scheduledStop: (() -> Unit)? = null
        val engine = engine(
            clock = { now },
            timer = LabSessionTimer { delay, callback ->
                assertEquals(LabSessionCaptureEngine.MAX_DURATION_MS, delay)
                scheduledStop = callback
                LabSessionTimer.Cancellation {}
            }
        )
        engine.start()
        now += LabSessionCaptureEngine.MAX_DURATION_MS
        scheduledStop!!.invoke()
        val completed = engine.state() as LabSessionCaptureState.COMPLETED
        assertTrue(completed.draft.timeWindow.autoStopped)
        assertEquals("TIMEOUT_3M", completed.draft.timeWindow.stopReason)
        assertEquals(LabSessionCaptureEngine.MAX_DURATION_MS, completed.draft.timeWindow.durationMs)
    }

    @Test
    fun oversizedLogcatKeepsCoreAndRecentErrorWithinFiveMibZipAndValidatesSchema() {
        var now = 1_800_000_000_000L
        val filler = "1800000000.100 1 1 I ReMRSS: ${"x".repeat(2048)}\n"
        val source = FakeCaptureSource().apply {
            logcatText = buildString {
                repeat(3_200) { append(filler) }
                append("1800000001.900 1 1 E ReMRSS: latest-error IMEI=123456789012345\n")
                append("1800000001.950 1 1 I ReMRSS: newest-tail\n")
            }
        }
        val engine = engine(source = source, clock = { now })
        engine.start()
        now += 2_000
        val completed = engine.stop("USER_STOP") as LabSessionCaptureState.COMPLETED
        assertEquals(LabSessionCaptureEngine.MAX_ARCHIVE_BYTES, completed.draft.sizeLimitBytes)
        assertTrue(completed.draft.knownGaps.any { it.probe == "session_logcat" && it.reason == "truncated_size_cap" })
        val log = completed.draft.entries.single { it.path == "logs/session_logcat.txt" }.content.toString(Charsets.UTF_8)
        assertTrue(log.contains("latest-error"))
        assertTrue(log.contains("newest-tail"))
        assertTrue(log.length < source.logcatText!!.length)
        assertTrue(completed.draft.entries.any { it.path == "diagnostics/failure_diagnostics.json" })
        assertTrue(completed.draft.entries.any { it.path == "snapshots/before_state.json" })
        assertTrue(completed.draft.entries.any { it.path == "snapshots/after_state.json" })

        val output = Files.createTempFile("session-capture", ".zip").toFile()
        val allRequiredPaths = completed.draft.entries.filterNot { it.optional }.map { it.path }.toSet()
        LabBundlePackager().writeZip(completed.draft, allRequiredPaths, output)
        assertTrue("zip was ${output.length()} bytes", output.length() <= LabSessionCaptureEngine.MAX_ARCHIVE_BYTES)
        ZipFile(output).use { zip ->
            assertNotNull(zip.getEntry("manifest.json"))
            assertNotNull(zip.getEntry("diagnostics/failure_diagnostics.json"))
            assertNotNull(zip.getEntry("snapshots/before_state.json"))
            assertNotNull(zip.getEntry("snapshots/after_state.json"))
            val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().readText()
            assertTrue(manifest.contains("truncated_size_cap"))
            val validation = ProcessBuilder("python3", "tools/validate_lab_bundle.py", output.absolutePath)
                .directory(findRepositoryRoot()).redirectErrorStream(true).start()
            val message = validation.inputStream.bufferedReader().readText()
            assertEquals(message, 0, validation.waitFor())
        }
        output.delete()
    }

    @Test
    fun optionalScreenshotsStayUncheckedUntilSelectedForArchive() {
        val engine = engine(clock = { 1_800_000_000_000L })
        engine.start()
        engine.attachScreenshot("rear", byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3))
        val completed = engine.stop("USER_STOP") as LabSessionCaptureState.COMPLETED
        val screenshot = completed.preview.entries.single { it.path == "attachments/rear.png" }
        assertTrue(screenshot.optional)
        assertFalse(screenshot.selected)

        val output = Files.createTempFile("session-screenshot", ".zip").toFile()
        val required = completed.draft.entries.filterNot { it.optional }.map { it.path }.toSet()
        LabBundlePackager().writeZip(completed.draft, required, output)
        ZipFile(output).use { assertEquals(null, it.getEntry("attachments/rear.png")) }
        LabBundlePackager().writeZip(completed.draft, required + "attachments/rear.png", output)
        ZipFile(output).use { assertNotNull(it.getEntry("attachments/rear.png")) }
        output.delete()
    }

    private fun engine(
        source: FakeCaptureSource = FakeCaptureSource(),
        clock: () -> Long,
        timer: LabSessionTimer = LabSessionTimer { _, _ -> LabSessionTimer.Cancellation {} },
        diagnostics: (Long, Long) -> LabSessionDiagnosticsSlice = { _, _ -> LabSessionDiagnosticsSlice("{\"records\":[]}", emptyList()) },
        releaseIsolationProvider: LabReleaseIsolationProvider = DefaultLabReleaseIsolationProvider,
        activeOverridesProvider: LabActiveOverridesProvider = DefaultLabActiveOverridesProvider,
    ) = LabSessionCaptureEngine(
        source = source,
        clock = clock,
        timer = timer,
        metadataProvider = LabProbeMetadataProvider { sampleMetadata() },
        diagnosticsProvider = diagnostics,
        releaseIsolationProvider = releaseIsolationProvider,
        activeOverridesProvider = activeOverridesProvider,
        logcatFilter = LabSessionLogcatFilter()
    )

    private class FakeCaptureSource : LabSessionCaptureSource {
        var beforeSnapshotCalls = 0
        var logcatText: String? = null
        override fun captureStateSnapshot(): String = if (beforeSnapshotCalls++ == 0) "before state" else "after state"
        override fun readLogcat(startedAtMs: Long, endedAtMs: Long) = logcatText.orEmpty()
    }

    private fun sampleMetadata() = LabProbeMetadata(
        LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0", 4000000, "compatibility", "mrss-compat"),
        LabDeviceMetadata("Xiaomi", "Xiaomi", "17 Pro", "miyu", "17 Pro", 36,
            "16", "OS3", "build", "a".repeat(64))
    )

    private fun findRepositoryRoot(): File {
        var current: File? = File(System.getProperty("user.dir"))
        while (current != null && !File(current, "tools/validate_lab_bundle.py").isFile) current = current.parentFile
        return requireNotNull(current) { "Cannot locate tools/validate_lab_bundle.py" }
    }
}
