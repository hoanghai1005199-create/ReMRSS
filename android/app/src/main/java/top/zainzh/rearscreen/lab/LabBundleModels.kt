package top.zainzh.rearscreen.lab

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class LabKnownGap(val probe: String, val reason: String, val detail: String) {
    fun toJson() = JSONObject().put("probe", probe).put("reason", reason).put("detail", detail)
}

data class LabAppMetadata(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val buildType: String,
    val uriScheme: String
) {
    fun toJson() = JSONObject()
        .put("packageName", packageName).put("versionName", versionName).put("versionCode", versionCode)
        .put("buildType", buildType).put("uriScheme", uriScheme)
}

data class LabDeviceMetadata(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val marketName: String,
    val sdkInt: Int,
    val release: String,
    val miuiVersion: String,
    val buildDisplay: String,
    val fingerprintHash: String
) {
    fun toJson() = JSONObject()
        .put("manufacturer", manufacturer).put("brand", brand).put("model", model).put("device", device)
        .put("marketName", marketName).put("sdkInt", sdkInt).put("release", release)
        .put("miuiVersion", miuiVersion).put("buildDisplay", buildDisplay).put("fingerprintHash", fingerprintHash)
}

data class LabTimeWindow(
    val startedAtUtc: String,
    val endedAtUtc: String,
    val durationMs: Long,
    val autoStopped: Boolean = false,
    val stopReason: String = "completed"
) {
    fun toJson() = JSONObject().put("startedAtUtc", startedAtUtc).put("endedAtUtc", endedAtUtc)
        .put("durationMs", durationMs).put("autoStopped", autoStopped).put("stopReason", stopReason)

    companion object {
        fun from(startedAt: Long, endedAt: Long) = LabTimeWindow(
            Instant.ofEpochMilli(startedAt).toString(), Instant.ofEpochMilli(endedAt).toString(),
            (endedAt - startedAt).coerceAtLeast(0)
        )
    }
}

data class LabReleaseIsolationState(
    val formalPackageName: String = "top.zainzh.rearscreen",
    val installed: Boolean = false,
    val isolated: Boolean = false,
    val wasEnabledBefore: Boolean? = null,
    val restoredAfterCapture: Boolean? = null,
    val mode: String = "NONE"
) {
    fun toJson() = JSONObject().put("formalPackageName", formalPackageName).put("installed", installed)
        .put("isolated", isolated).put("wasEnabledBefore", wasEnabledBefore ?: JSONObject.NULL)
        .put("restoredAfterCapture", restoredAfterCapture ?: JSONObject.NULL).put("mode", mode)
}

data class LabOverrideEntry(val domain: String, val key: String, val value: Any?) {
    fun toJson() = JSONObject().put("domain", domain).put("key", key).put("value", value ?: JSONObject.NULL)
}

data class LabBundleEntry(
    val path: String,
    val content: ByteArray,
    val category: String,
    val optional: Boolean = false,
    val selected: Boolean = !optional,
    val redacted: Boolean = true,
    val redactionCounts: Map<String, Int> = emptyMap(),
    val textPreview: String? = content.toString(Charsets.UTF_8).takeIf { isUtf8(content) }
) {
    val sizeBytes: Int get() = content.size

    companion object {
        private fun isUtf8(bytes: ByteArray): Boolean = bytes.none { it == 0.toByte() } && try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)); true
        } catch (_: Exception) { false }
    }
}

data class LabBundleDraft(
    val captureMode: String,
    val timeWindow: LabTimeWindow,
    val app: LabAppMetadata,
    val device: LabDeviceMetadata,
    val releaseIsolation: LabReleaseIsolationState = LabReleaseIsolationState(),
    val activeOverrides: List<LabOverrideEntry> = emptyList(),
    val entries: List<LabBundleEntry>,
    val knownGaps: List<LabKnownGap> = emptyList(),
    val correlatedOperationIds: List<String> = emptyList(),
    val sizeLimitBytes: Long = 0
)

data class LabBundlePreviewEntry(
    val path: String,
    val sizeBytes: Int,
    val category: String,
    val redacted: Boolean,
    val optional: Boolean,
    val selected: Boolean,
    val textPreview: String?,
    val redactionCounts: Map<String, Int>
)

data class LabBundlePreview(
    val entries: List<LabBundlePreviewEntry>,
    val knownGaps: List<LabKnownGap>,
    val totalSelectedBytes: Long,
    val redactionCounts: Map<String, Int>
)
