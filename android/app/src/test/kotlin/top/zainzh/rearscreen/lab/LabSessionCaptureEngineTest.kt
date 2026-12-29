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
    fun retainsTimestampSummariesAndDropsUnattributedRuntimeBodies() {
        val localBase = LocalDateTime.of(2026, 12, 7, 14, 0, 0)
        val startedAt = localBase.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val epochSeconds = startedAt / 1000L
        val filter = LabSessionLogcatFilter()
        val epoch = filter.filter(
            "$epochSeconds.100000  123  456 E AndroidRuntime: PRIVATE_EPOCH_CRASH_BODY\n" +
                "$epochSeconds.200000  123  456 I ReMRSS: SAFE_EPOCH_MESSAGE",
            startedAt,
            startedAt + 500
        )
        val threadtime = filter.filter(
            "12-07 14:00:00.100  123  456 E AndroidRuntime: PRIVATE_THREADTIME_CRASH_BODY\n" +
                "12-07 14:00:00.200  123  456 I ReMRSS: SAFE_THREADTIME_MESSAGE",
            startedAt,
            startedAt + 500
        )

        assertTrue(epoch.text.contains("timestampMs=${startedAt + 200}"))
        assertTrue(threadtime.text.contains("timestampMs=${startedAt + 200}"))
        assertFalse(epoch.text.contains("PRIVATE_EPOCH_CRASH_BODY"))
        assertFalse(threadtime.text.contains("PRIVATE_THREADTIME_CRASH_BODY"))
        assertFalse(epoch.text.contains("SAFE_EPOCH_MESSAGE"))
        assertFalse(threadtime.text.contains("SAFE_THREADTIME_MESSAGE"))
        assertEquals(1, epoch.droppedThirdPartyLines)
        assertEquals(1, threadtime.droppedThirdPartyLines)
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

        assertTrue(result.text.contains("I/ReMRSS: timestampMs="))
        assertTrue(result.text.contains("W/AiRearWallpaper: timestampMs="))
        assertTrue(result.text.contains("I/RearCompatibility: timestampMs="))
        assertTrue(result.text.contains("I/ReMRSS: timestampMs="))
        assertTrue(result.text.contains("W/DisplayManager: timestampMs="))
        assertFalse(result.text.contains("rear display connected"))
        assertFalse(result.text.contains("pandora archive validation"))
        assertFalse(result.text.contains("launcher_candidates pandora ready"))
        assertFalse(result.text.contains("rear route ready"))
        assertFalse(result.text.contains("display state=ON"))
        assertFalse(result.text.contains("AndroidRuntime"))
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
        val filler = "1800000000.100 1 1 I ReMRSS: x\n"
        val source = FakeCaptureSource().apply {
            logcatText = buildString {
                append("1800000000.050 1 1 E ReMRSS: earliest-error\n")
                repeat(140_000) { append(filler) }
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
        assertTrue(log.contains("timestampMs=1800000000050"))
        assertTrue(log.contains("timestampMs=1800000001900"))
        assertTrue(log.contains("timestampMs=1800000001950"))
        assertFalse(log.contains("earliest-error"))
        assertFalse(log.contains("latest-error"))
        assertFalse(log.contains("newest-tail"))
        assertTrue(log.toByteArray(Charsets.UTF_8).size <= LabSessionCaptureEngine.MAX_ARCHIVE_BYTES)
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
            val exportedLog = zip.getInputStream(zip.getEntry("logs/session_logcat.txt")).bufferedReader().readText()
            assertFalse(exportedLog.contains("earliest-error"))
            assertFalse(exportedLog.contains("latest-error"))
            assertTrue(LabSessionLogcatFilter.hasSafeSummaryLines(exportedLog))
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
    fun filteredSessionSnapshotAndLogBodiesStayOutOfValidatedZip() {
        var now = 1_800_000_000_000L
        val bridge = object : LabPrivilegedBridge {
            override fun isConnected() = true
            override fun getCompatibilityDiagnosticsRaw() = """{"displays":[{"id":2,"width":976,"height":596,"density":450,"type":1,"name":"PRIVATE_DISPLAY_NAME","uniqueId":"PRIVATE_UNIQUE_ID"}],"launchers":["com.private.launcher/.HomeActivity"]}"""
            override fun getRearDisplayStateRaw() = """{"selectedId":2,"width":976,"height":596,"launchers":["com.private.launcher/.HomeActivity"]}"""
            override fun getRearPhysicalDisplayId() = "PRIVATE_PHYSICAL_DISPLAY_ID"
            override fun getRearCastViewportRaw() = """{"physicalWidth":976,"physicalHeight":596,"top":28,"bottom":596,"left":0,"right":976,"name":"PRIVATE_DISPLAY_NAME","uniqueId":"PRIVATE_UNIQUE_ID"}"""
            override fun runShellReadOnly(command: String) = null
        }
        val source = LabPrivilegedSessionCaptureSource(bridge) { _, _ ->
            """1800000000.100 123 123 I/ReMRSS: PRIVATE_APP_LOG_BODY
                1800000000.200 124 124 E/com.private.shopping: THIRD_PARTY_COMPONENT_AND_BODY
                1800000000.300 125 125 E/AndroidRuntime: UNRELATED_RUNTIME_CRASH_BODY
                1800000000.400 126 126 W/DisplayManager: private display name and raw state
                1800000002.000 127 127 I/ReMRSS: OUTSIDE_CAPTURE_WINDOW
            """.trimIndent()
        }
        val engine = LabSessionCaptureEngine(
            source = source,
            clock = { now },
            timer = LabSessionTimer { _, _ -> LabSessionTimer.Cancellation {} },
            metadataProvider = LabProbeMetadataProvider {
                LabProbeMetadata(
                    LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0-compat", 40000, "compatibility", "mrss-compat"),
                    LabDeviceMetadata("Xiaomi", "Xiaomi", "Model-X", "device-x", "Model-X", 36, "16", "OS3", "Build-X", "a".repeat(64)),
                )
            },
            diagnosticsProvider = { start, end ->
                LabSessionDiagnosticsSlice(
                    """{"schemaVersion":1,"windowStartMs":$start,"windowEndMs":$end,"records":[
                        {"operationId":"op-display","timestampMs":$start,"feature":"display","reason":"display_unsupported"},
                        {"operationId":"op-notification","timestampMs":$end,"feature":"notification","reason":"notification_display_failed"}
                    ]}""",
                    listOf("op-display", "op-notification"),
                )
            },
        )
        engine.start()
        now += 500
        val completed = engine.stop("USER_STOP") as LabSessionCaptureState.COMPLETED
        val output = Files.createTempFile("privacy-session", ".zip").toFile()
        val selectedPaths = completed.preview.entries.filter { it.selected }.map { it.path }.toSet()

        try {
            LabBundlePackager().writeZip(completed.draft, selectedPaths, output)
            val root = findRepositoryRoot()
            val validation = ProcessBuilder("python3", "tools/validate_lab_bundle.py", output.absolutePath)
                .directory(root).redirectErrorStream(true).start()
            val message = validation.inputStream.bufferedReader().readText()
            assertEquals(message, 0, validation.waitFor())
            ZipFile(output).use { zip ->
                val before = zip.getInputStream(zip.getEntry("snapshots/before_state.json")).bufferedReader().readText()
                val after = zip.getInputStream(zip.getEntry("snapshots/after_state.json")).bufferedReader().readText()
                val diagnostics = zip.getInputStream(zip.getEntry("diagnostics/failure_diagnostics.json")).bufferedReader().readText()
                val log = zip.getInputStream(zip.getEntry("logs/session_logcat.txt")).bufferedReader().readText()
                val archiveText = listOf(before, after, diagnostics, log).joinToString("\n")
                listOf(
                    "PRIVATE_DISPLAY_NAME", "PRIVATE_UNIQUE_ID", "PRIVATE_PHYSICAL_DISPLAY_ID",
                    "com.private.launcher/.HomeActivity", "PRIVATE_APP_LOG_BODY", "THIRD_PARTY_COMPONENT_AND_BODY",
                    "UNRELATED_RUNTIME_CRASH_BODY", "private display name and raw state", "OUTSIDE_CAPTURE_WINDOW",
                ).forEach { assertFalse("ZIP leaked $it", archiveText.contains(it)) }
                val beforeState = JSONObject(before)
                assertEquals(2, beforeState.getJSONObject("rearDisplayState").getInt("selectedId"))
                assertEquals(976, beforeState.getJSONObject("rearCastViewport").getInt("physicalWidth"))
                assertEquals(28, beforeState.getJSONObject("rearCastViewport").getInt("top"))
                val records = JSONObject(diagnostics).getJSONArray("records")
                assertEquals(2, records.length())
                assertEquals("display", records.getJSONObject(0).getString("feature"))
                assertEquals("notification", records.getJSONObject(1).getString("feature"))
                assertTrue(LabSessionLogcatFilter.hasSafeSummaryLines(log))
                completed.preview.entries.filter { it.selected }.forEach { entry ->
                    assertEquals(entry.textPreview, zip.getInputStream(zip.getEntry(entry.path)).bufferedReader().readText())
                }
            }
        } finally {
            output.delete()
        }
    }

    @Test
    fun sessionZipKeepsSafeCompatibilityEventsAndVirtualInputStateAcrossTheWindow() {
        var now = 1_800_000_000_000L
        var snapshots = 0
        val bridge = object : LabPrivilegedBridge {
            override fun isConnected() = true
            override fun getCompatibilityDiagnosticsRaw(): String {
                snapshots++
                val before = snapshots == 1
                return """{
                    "display":{"selectedId":2,"displays":[
                        {"id":0,"type":1,"width":1200,"height":2608,"density":480,"rotation":0},
                        {"id":2,"type":1,"width":976,"height":596,"density":450,"rotation":0,"state":2}
                    ]},
                    "events":["1800000000100 virtual_start_failed detail=PRIVATE_EVENT_BODY",
                              "1800000000200 unknown_event detail=PRIVATE_UNKNOWN_BODY"],
                    "virtualCast":{"state":"RUNNING","outputAvailable":${!before},"resourcesStopped":$before,
                                   "display":2,"density":450,"reason":"PRIVATE_REASON"},
                    "inputProxy":{"state":"STOPPED","outputAvailable":${!before},"resourcesStopped":$before,
                                   "events":4,"reason":"PRIVATE_REASON"},
                    "launchers":["com.private.launcher/.HomeActivity"]
                }"""
            }
            override fun getRearDisplayStateRaw() = "{}"
            override fun getRearPhysicalDisplayId() = "PRIVATE_PHYSICAL_ID"
            override fun getRearCastViewportRaw() = "{}"
            override fun runShellReadOnly(command: String) = null
        }
        val engine = LabSessionCaptureEngine(
            source = LabPrivilegedSessionCaptureSource(bridge) { _, _ -> "" },
            clock = { now },
            timer = LabSessionTimer { _, _ -> LabSessionTimer.Cancellation {} },
            metadataProvider = LabProbeMetadataProvider {
                LabProbeMetadata(
                    LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0-compat", 40000, "compatibility", "mrss-compat"),
                    LabDeviceMetadata("Xiaomi", "Xiaomi", "Model-X", "device-x", "Model-X", 36, "16", "OS3", "Build-X", "a".repeat(64)),
                )
            },
            diagnosticsProvider = { start, end -> LabSessionDiagnosticsSlice("{\"records\":[]}", emptyList()) },
        )
        engine.start()
        now += 500
        val completed = engine.stop("USER_STOP") as LabSessionCaptureState.COMPLETED
        val output = Files.createTempFile("compatibility-session", ".zip").toFile()
        try {
            val required = completed.draft.entries.filterNot { it.optional }.map { it.path }.toSet()
            LabBundlePackager().writeZip(completed.draft, required, output)
            val validation = ProcessBuilder("python3", "tools/validate_lab_bundle.py", output.absolutePath)
                .directory(findRepositoryRoot()).redirectErrorStream(true).start()
            val message = validation.inputStream.bufferedReader().readText()
            assertEquals(message, 0, validation.waitFor())
            ZipFile(output).use { zip ->
                val before = zip.getInputStream(zip.getEntry("snapshots/before_state.json")).bufferedReader().readText()
                val after = zip.getInputStream(zip.getEntry("snapshots/after_state.json")).bufferedReader().readText()
                val archiveText = before + after
                assertTrue(archiveText.contains("virtual_start_failed"))
                assertFalse(archiveText.contains("PRIVATE_EVENT_BODY"))
                assertFalse(archiveText.contains("PRIVATE_UNKNOWN_BODY"))
                assertFalse(archiveText.contains("com.private.launcher/.HomeActivity"))
                val beforeCompatibility = JSONObject(before).getJSONObject("compatibilityDiagnostics")
                val afterCompatibility = JSONObject(after).getJSONObject("compatibilityDiagnostics")
                assertEquals(2, beforeCompatibility.getJSONObject("display").getInt("selectedId"))
                assertEquals(beforeCompatibility.getJSONObject("display").toString(),
                    afterCompatibility.getJSONObject("display").toString())
                assertEquals(976, beforeCompatibility.getJSONObject("display").getJSONArray("displays")
                    .getJSONObject(1).getInt("width"))
                assertEquals(1, beforeCompatibility.getJSONArray("events").length())
                assertEquals(false, beforeCompatibility.getJSONObject("virtualCast").getBoolean("outputAvailable"))
                assertEquals(true, beforeCompatibility.getJSONObject("virtualCast").getBoolean("resourcesStopped"))
                assertEquals(true, afterCompatibility.getJSONObject("virtualCast").getBoolean("outputAvailable"))
                assertEquals(false, afterCompatibility.getJSONObject("virtualCast").getBoolean("resourcesStopped"))
                assertEquals(false, beforeCompatibility.getJSONObject("inputProxy").getBoolean("outputAvailable"))
                assertEquals(true, afterCompatibility.getJSONObject("inputProxy").getBoolean("outputAvailable"))
            }
        } finally {
            output.delete()
        }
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
