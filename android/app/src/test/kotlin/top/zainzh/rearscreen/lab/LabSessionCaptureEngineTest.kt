package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipFile

class LabSessionCaptureEngineTest {
    @Test
    fun acceptsRealEpochAndThreadtimeLogcatFormats() {
        val localBase = LocalDateTime.of(2026, 12, 7, 14, 0, 0)
        val startedAt = localBase.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val epochSeconds = startedAt / 1000L
        val filter = LabSessionLogcatFilter()
        val epoch = filter.filter(
            "$epochSeconds.100000  123  456 E AndroidRuntime: epoch failure",
            startedAt,
            startedAt + 500
        )
        val threadtime = filter.filter(
            "12-07 14:00:00.100  123  456 E AndroidRuntime: threadtime failure",
            startedAt,
            startedAt + 500
        )

        assertTrue(epoch.text.contains("epoch failure"))
        assertTrue(threadtime.text.contains("threadtime failure"))
    }

    @Test
    fun filtersLogcatByWindowAndRearScreenRelevanceThenRedactsSensitiveFields() {
        val filter = LabSessionLogcatFilter()
        val result = filter.filter(
            """
                1800000000.100  123  123 I ReMRSS: rear display connected token=secret-token
                1800000000.110  123  123 W AiRearWallpaper: apply failed pandora archive validation
                1800000000.120  123  123 I RearCompatibility: launcher_candidates pandora ready
                1800000000.125  126  126 top.zainzh.rearscreen.compat I Activity: rear route ready
                1800000000.150  321  321 E com.example.shopping: private purchase history
                1800000000.200  124  124 W DisplayManager: display state=ON IMEI=123456789012345 MAC=02:11:22:33:44:55
                1800000001.100  125  125 I ReMRSS: android.text='private notification body' token=secret-token
            """.trimIndent(),
            startedAtMs = 1_800_000_000_000L,
            endedAtMs = 1_800_000_000_500L
        )

        assertTrue(result.text.contains("rear display connected"))
        assertTrue(result.text.contains("apply failed pandora archive validation"))
        assertTrue(result.text.contains("launcher_candidates pandora ready"))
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

        assertEquals("{\"state\":\"before\"}", completed.draft.entries.single { it.path == "snapshots/before_state.json" }.content.toString(Charsets.UTF_8))
        assertEquals("{\"state\":\"after\"}", completed.draft.entries.single { it.path == "snapshots/after_state.json" }.content.toString(Charsets.UTF_8))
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
    fun cancelReleasesTimerAndReturnsEngineToIdle() {
        var now = 1_800_000_000_000L
        var scheduledStop: (() -> Unit)? = null
        var cancellations = 0
        val engine = engine(
            clock = { now },
            timer = LabSessionTimer { _, callback ->
                scheduledStop = callback
                LabSessionTimer.Cancellation { cancellations++ }
            }
        )

        engine.start()
        engine.cancel()
        now += LabSessionCaptureEngine.MAX_DURATION_MS
        scheduledStop!!.invoke()

        assertEquals(1, cancellations)
        assertTrue(engine.state() is LabSessionCaptureState.IDLE)
    }

    @Test
    fun autoStopDispatchesCompletionAndCoreEvidenceIsBoundedInsteadOfThrowing() {
        var now = 1_800_000_000_000L
        var scheduledStop: (() -> Unit)? = null
        val queued = mutableListOf<Runnable>()
        var notified: LabSessionCaptureState.COMPLETED? = null
        val hugeSnapshot = """{"records":[{"message":"${"x".repeat(2 * 1024 * 1024)}"}]}"""
        val source = FakeCaptureSource().apply {
            beforeSnapshot = hugeSnapshot
            afterSnapshot = hugeSnapshot
        }
        val hugeDiagnostics = """{"records":[{"timestampMs":1800000000000,"message":"${"y".repeat(2 * 1024 * 1024)}"}]}"""
        val engine = engine(
            source = source,
            clock = { now },
            timer = LabSessionTimer { _, callback ->
                scheduledStop = callback
                LabSessionTimer.Cancellation {}
            },
            diagnostics = { _, _ -> LabSessionDiagnosticsSlice(hugeDiagnostics, emptyList()) },
            completionExecutor = { queued += it },
            onAutoStopped = { notified = it }
        )

        engine.start()
        now += LabSessionCaptureEngine.MAX_DURATION_MS
        scheduledStop!!.invoke()
        val completed = engine.state() as LabSessionCaptureState.COMPLETED
        val coreEntries = completed.draft.entries.filter { it.category != "log" && !it.optional }

        assertTrue(coreEntries.sumOf { it.content.size.toLong() } <= LabSessionCaptureEngine.MAX_ARCHIVE_BYTES)
        assertTrue(completed.draft.knownGaps.any { it.probe == "capture_core_evidence" && it.reason == "truncated_size_cap" })
        coreEntries.filter { it.path.endsWith(".json") }.forEach { JSONObject(it.content.toString(Charsets.UTF_8)) }
        assertEquals(1, queued.size)
        assertEquals(null, notified)
        queued.single().run()
        assertEquals(completed, notified)
    }

    @Test
    fun oversizedLogcatKeepsCoreAndRecentErrorWithinFiveMibZipAndValidatesSchema() {
        var now = 1_800_000_000_000L
        val filler = "1800000000.100 1 1 I ReMRSS: ${"x".repeat(2048)}\n"
        val source = FakeCaptureSource().apply {
            logcatText = buildString {
                append("1800000000.050 1 1 E ReMRSS: earliest-error\n")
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
        assertTrue(log.contains("earliest-error"))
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
        completionExecutor: (Runnable) -> Unit = { it.run() },
        onAutoStopped: ((LabSessionCaptureState.COMPLETED) -> Unit)? = null,
    ) = LabSessionCaptureEngine(
        source = source,
        clock = clock,
        timer = timer,
        metadataProvider = LabProbeMetadataProvider { sampleMetadata() },
        diagnosticsProvider = diagnostics,
        releaseIsolationProvider = releaseIsolationProvider,
        activeOverridesProvider = activeOverridesProvider,
        logcatFilter = LabSessionLogcatFilter(),
        completionExecutor = completionExecutor,
        onAutoStopped = onAutoStopped,
    )

    private class FakeCaptureSource : LabSessionCaptureSource {
        var beforeSnapshotCalls = 0
        var logcatText: String? = null
        var beforeSnapshot = "{\"state\":\"before\"}"
        var afterSnapshot = "{\"state\":\"after\"}"
        override fun captureStateSnapshot(): String = if (beforeSnapshotCalls++ == 0) beforeSnapshot else afterSnapshot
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
