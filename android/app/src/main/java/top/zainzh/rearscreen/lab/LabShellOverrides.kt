package top.zainzh.rearscreen.lab

import org.json.JSONObject
import org.json.JSONTokener
import top.zainzh.rearscreen.BuildConfig
import java.io.File

/** Read-only view of the small compatibility override payload copied to the Shizuku/Root shell. */
object LabShellOverrides {
    const val FILE_PATH = "/data/local/tmp/remrss_compat_overrides.json"

    @JvmStatic
    fun current(): LabCompatibilityOverrides {
        if (!BuildConfig.LAB_DIAGNOSTICS) return LabCompatibilityOverrides()
        return runCatching { parse(File(FILE_PATH).readText(Charsets.UTF_8)) }.getOrDefault(LabCompatibilityOverrides())
    }

    @JvmStatic
    fun parse(rawJson: String?): LabCompatibilityOverrides {
        if (rawJson.isNullOrBlank()) return LabCompatibilityOverrides()
        return runCatching {
            require(LabJsonTruncation.isValidJson(rawJson)) { "Invalid JSON payload" }
            val value = JSONTokener(rawJson).nextValue() as? JSONObject ?: return LabCompatibilityOverrides()
            val displayId = value.optInt("forcedRearDisplayId", -1).takeIf { it > 0 }
            val touchPath = value.optString("forcedTouchDevicePath", "")
                .takeIf { it.matches(Regex("/dev/input/event\\d+")) }
            val routing = runCatching {
                InputRoutingOverride.valueOf(value.optString("inputRoutingOverride"))
            }.getOrDefault(InputRoutingOverride.DEFAULT)
            val timeoutMultiplier = value.optInt("verificationTimeoutMultiplier", 1).takeIf { it in 1..3 } ?: 1
            LabCompatibilityOverrides(
                forcedRearDisplayId = displayId,
                forcedTouchDevicePath = touchPath,
                inputRoutingOverride = routing,
                verificationTimeoutMultiplier = timeoutMultiplier
            )
        }.getOrDefault(LabCompatibilityOverrides())
    }

    @JvmStatic
    fun resolveVerificationTimeout(baseTimeoutMs: Long): Long =
        if (BuildConfig.LAB_DIAGNOSTICS) {
            LabCompatibilityOverrides.resolveVerificationTimeout(current(), baseTimeoutMs)
        } else baseTimeoutMs
}
