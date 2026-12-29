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
        val castViewport = read("rear_cast_viewport") { bridge.getRearCastViewportRaw() }
        val displayDump = if (!LabDeviceSnapshotProjection.hasDisplayInventory(compatibility, rearState)) {
            read("dumpsys_display") { bridge.runShellReadOnly("dumpsys display") }
        } else null
        val input = read("dumpsys_input") { bridge.runShellReadOnly("dumpsys input") }
        val getevent = read("input_devices_getevent") { bridge.runShellReadOnly("getevent -pl") }
        val snapshot = LabDeviceSnapshotProjection.project(
            compatibility, rearState, castViewport, displayDump, input, getevent,
        )
        if (snapshot.viewportJson == null) {
            gaps += LabKnownGap("camera_cutout_geometry", "unavailable", "Rear cast viewport did not provide structured safe-area geometry.")
        }

        val entries = mutableListOf(
            textEntry("snapshots/compatibility_raw.json", snapshot.compatibilityJson, "snapshot"),
            textEntry("snapshots/camera_cutout_geometry.json", JSONObject()
                .put("rearCastViewport", snapshot.viewportJson?.let(::JSONObject) ?: JSONObject.NULL).toString(2), "snapshot"),
            textEntry("snapshots/rear_display_state.json", snapshot.rearStateJson, "snapshot"),
            textEntry("snapshots/dumpsys_display.txt", snapshot.displayText, "snapshot"),
            textEntry("snapshots/dumpsys_window_displays.txt", snapshot.windowText, "snapshot"),
            textEntry("snapshots/dumpsys_input.txt", snapshot.inputText, "snapshot"),
            textEntry("snapshots/input_devices_getevent.txt", snapshot.geteventText, "snapshot"),
            textEntry("snapshots/launcher_candidates.txt", "[]", "snapshot")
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

}
