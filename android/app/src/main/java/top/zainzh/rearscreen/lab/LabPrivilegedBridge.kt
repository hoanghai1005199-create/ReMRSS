package top.zainzh.rearscreen.lab

import android.content.Context
import android.os.Build
import top.zainzh.rearscreen.BuildConfig
import top.zainzh.rearscreen.TaskServiceManager
import java.security.MessageDigest

/** Existing privileged connection only; implementations must not request or acquire privileges. */
interface LabPrivilegedBridge {
    fun isConnected(): Boolean
    fun getCompatibilityDiagnosticsRaw(): String?
    fun getRearDisplayStateRaw(): String?
    fun getRearPhysicalDisplayId(): String?
    fun getRearCastViewportRaw(): String?
    fun runShellReadOnly(command: String): String?
}

class TaskServiceLabBridge : LabPrivilegedBridge {
    override fun isConnected() = TaskServiceManager.isConnectedForLab()
    override fun getCompatibilityDiagnosticsRaw() = TaskServiceManager.readCompatibilityDiagnosticsForLab()
    override fun getRearDisplayStateRaw() = TaskServiceManager.readConnectedRearDisplayState()
    override fun getRearPhysicalDisplayId() = TaskServiceManager.readRearPhysicalDisplayIdForLab()
    override fun getRearCastViewportRaw() = TaskServiceManager.readRearCastViewportForLab()
    override fun runShellReadOnly(command: String) = TaskServiceManager.runReadOnlyShellForLab(command)
}

fun interface LabReleaseIsolationProvider {
    fun currentState(): LabReleaseIsolationState
}

object DefaultLabReleaseIsolationProvider : LabReleaseIsolationProvider {
    override fun currentState() = LabReleaseIsolationState()
}

fun interface LabActiveOverridesProvider {
    fun activeOverrides(): List<LabOverrideEntry>
}

object DefaultLabActiveOverridesProvider : LabActiveOverridesProvider {
    override fun activeOverrides() = emptyList<LabOverrideEntry>()
}

data class LabProbeMetadata(val app: LabAppMetadata, val device: LabDeviceMetadata)

fun interface LabProbeMetadataProvider {
    fun currentMetadata(): LabProbeMetadata
}

class AndroidLabProbeMetadataProvider(private val context: Context) : LabProbeMetadataProvider {
    override fun currentMetadata(): LabProbeMetadata {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val app = LabAppMetadata(
            context.packageName, packageInfo.versionName ?: "unknown", packageInfo.longVersionCode,
            BuildConfig.BUILD_TYPE, BuildConfig.URI_SCHEME
        )
        val fingerprintHash = MessageDigest.getInstance("SHA-256")
            .digest(Build.FINGERPRINT.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val device = LabDeviceMetadata(
            Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(), Build.MODEL.orEmpty(), Build.DEVICE.orEmpty(),
            Build.MODEL.orEmpty(), Build.VERSION.SDK_INT,
            Build.VERSION.RELEASE.orEmpty(), Build.VERSION.INCREMENTAL.orEmpty(), Build.DISPLAY.orEmpty(), fingerprintHash
        )
        return LabProbeMetadata(app, device)
    }
}

const val FORMAL_PACKAGE_NAME = "top.zainzh.rearscreen"
