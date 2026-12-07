package top.zainzh.rearscreen.lab

import org.json.JSONObject
import java.time.Instant

class LabDeviceProbeEngine(
    private val bridge: LabPrivilegedBridge,
    private val clock: () -> Long,
    private val metadataProvider: LabProbeMetadataProvider,
    private val releaseIsolationProvider: LabReleaseIsolationProvider = DefaultLabReleaseIsolationProvider,
    private val activeOverridesProvider: LabActiveOverridesProvider = DefaultLabActiveOverridesProvider,
    private val failureDiagnostics: () -> String? = { null }
) {
    constructor(
        bridge: LabPrivilegedBridge,
        clock: () -> Long,
        context: android.content.Context,
        releaseIsolationProvider: LabReleaseIsolationProvider = DefaultLabReleaseIsolationProvider,
        failureDiagnostics: () -> String? = { null }
    ) : this(
        bridge, clock, AndroidLabProbeMetadataProvider(context), releaseIsolationProvider,
        StoredLabActiveOverridesProvider(LabOverrideStore(context)), failureDiagnostics
    )

    fun capture(): LabBundleDraft {
        val started = clock()
        val gaps = mutableListOf<LabKnownGap>()
        val connected = try { bridge.isConnected() } catch (error: Exception) {
            gaps += LabKnownGap("privileged_connection", "probe_failed", error.javaClass.simpleName)
            false
        }
        if (!connected && gaps.none { it.probe == "privileged_connection" }) {
            gaps += LabKnownGap("privileged_connection", "not_connected", "No authorized privileged service is currently connected.")
        }

        fun read(probe: String, action: () -> String?): String? {
            if (!connected) {
                gaps += LabKnownGap(probe, "privilege_disconnected", "The privileged service was not connected during this capture.")
                return null
            }
            return try {
                val value = action()
                if (value.isNullOrBlank()) {
                    gaps += LabKnownGap(probe, "empty_result", "The probe returned no data.")
                    null
                } else value
            } catch (error: Exception) {
                gaps += LabKnownGap(probe, "probe_failed", error.javaClass.simpleName)
                null
            }
        }

        val compatibility = read("compatibility_diagnostics") { bridge.getCompatibilityDiagnosticsRaw() }
        val rearState = read("rear_display_state") { bridge.getRearDisplayStateRaw() }
        val physicalId = read("rear_physical_display_id") { bridge.getRearPhysicalDisplayId() }
        val castViewport = read("rear_cast_viewport") { bridge.getRearCastViewportRaw() }
        val cutoutGeometry = castViewport?.let { viewport ->
            runCatching { JSONObject().put("rearCastViewport", JSONObject(viewport)).toString(2) }.getOrNull()
        }
        if (cutoutGeometry == null) {
            gaps += LabKnownGap("camera_cutout_geometry", "unavailable", "Rear cast viewport did not provide structured safe-area geometry.")
        }
        val display = read("dumpsys_display") { bridge.runShellReadOnly("dumpsys display") }
        val window = read("dumpsys_window_displays") { bridge.runShellReadOnly("dumpsys window displays") }
        val input = read("dumpsys_input") { bridge.runShellReadOnly("dumpsys input") }
        val getevent = read("input_devices_getevent") { bridge.runShellReadOnly("getevent -pl") }
        val launchers = read("launcher_candidates") {
            bridge.runShellReadOnly("cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
        }

        val entries = mutableListOf(
            textEntry("snapshots/compatibility_raw.json", compatibility ?: "{}", "snapshot"),
            textEntry("snapshots/camera_cutout_geometry.json", cutoutGeometry ?: "{\"available\":false}", "snapshot"),
            textEntry("snapshots/rear_display_state.json", JSONObject()
                .put("rearDisplayState", rearState ?: JSONObject.NULL)
                .put("rearPhysicalDisplayId", physicalId ?: JSONObject.NULL)
                .put("rearCastViewport", castViewport ?: JSONObject.NULL).toString(2), "snapshot"),
            textEntry("snapshots/dumpsys_display.txt", relevantSlice(display, "display"), "snapshot"),
            textEntry("snapshots/dumpsys_window_displays.txt", relevantSlice(window, "display", "rear", "window"), "snapshot"),
            textEntry("snapshots/dumpsys_input.txt", relevantSlice(input, "input", "device", "display", "rear"), "snapshot"),
            textEntry("snapshots/input_devices_getevent.txt", getevent.orEmpty(), "snapshot"),
            textEntry("snapshots/launcher_candidates.txt", launchers.orEmpty(), "snapshot")
        )
        try {
            val diagnostics = failureDiagnostics()
            if (!diagnostics.isNullOrBlank()) {
                entries += textEntry("diagnostics/failure_diagnostics.json", diagnostics, "diagnostics")
            }
        } catch (error: Exception) {
            gaps += LabKnownGap("failure_diagnostics", "probe_failed", error.javaClass.simpleName)
        }
        val ended = clock()
        val metadata = metadataProvider.currentMetadata()
        return LabBundleDraft(
            captureMode = "DEVICE_PROBE",
            timeWindow = LabTimeWindow(Instant.ofEpochMilli(started).toString(), Instant.ofEpochMilli(ended).toString(), (ended - started).coerceAtLeast(0)),
            app = metadata.app,
            device = metadata.device,
            releaseIsolation = releaseIsolationProvider.currentState(),
            activeOverrides = activeOverridesProvider.activeOverrides(),
            entries = entries,
            knownGaps = gaps,
            sizeLimitBytes = 0
        )
    }

    private fun textEntry(path: String, text: String, category: String): LabBundleEntry {
        val result = LabRedactor.redact(text)
        return LabBundleEntry(
            path = path, content = result.text.toByteArray(Charsets.UTF_8), category = category,
            redacted = true, redactionCounts = result.countsByRule
        )
    }

    private fun relevantSlice(raw: String?, vararg keywords: String): String {
        if (raw.isNullOrBlank()) return ""
        val lines = raw.lines()
        val selected = BooleanArray(lines.size)
        lines.forEachIndexed { index, line ->
            if (keywords.any { line.contains(it, ignoreCase = true) }) {
                for (neighbor in (index - 1).coerceAtLeast(0)..(index + 1).coerceAtMost(lines.lastIndex)) selected[neighbor] = true
            }
        }
        return lines.filterIndexed { index, _ -> selected[index] }.joinToString("\n")
    }
}
