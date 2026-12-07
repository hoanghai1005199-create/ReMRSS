package top.zainzh.rearscreen.lab

import android.content.Context
import android.content.SharedPreferences
import top.zainzh.rearscreen.BuildConfig

enum class InputRoutingOverride { DEFAULT, FORCE_INPUT_PROXY, FORCE_DIRECT_TOUCH }
enum class InputRouting { INPUT_PROXY, DIRECT_TOUCH }
enum class CastModeOverride { DEFAULT, FORCE_DIRECT, FORCE_VIRTUAL }
enum class CastMode { DIRECT, VIRTUAL }
enum class TriStateOverride { DEFAULT, FORCE_ON, FORCE_OFF }
enum class ViewportOverride { DEFAULT, FORCE_SAFE_AREA, FORCE_FULL_VIEWPORT }
enum class ViewportMode { SAFE_AREA, FULL }
enum class RotationPolicyOverride { DEFAULT, LOCK_0, LOCK_90, LOCK_180, LOCK_270, FOLLOW_MAIN }
enum class PrivilegeBackendOverride { DEFAULT, PREFER_SHIZUKU, PREFER_ROOT }
enum class PrivilegeBackendChoice { SHIZUKU, ROOT }

/** Only the five L2 compatibility seams belong here; normal product preferences stay elsewhere. */
data class LabCompatibilityOverrides(
    val forcedRearDisplayId: Int? = null,
    val forcedTouchDevicePath: String? = null,
    val inputRoutingOverride: InputRoutingOverride = InputRoutingOverride.DEFAULT,
    val castModeOverride: CastModeOverride = CastModeOverride.DEFAULT,
    val densityCompatOverride: TriStateOverride = TriStateOverride.DEFAULT,
    val viewportOverride: ViewportOverride = ViewportOverride.DEFAULT,
    val rotationPolicyOverride: RotationPolicyOverride = RotationPolicyOverride.DEFAULT,
    val privilegeBackendOverride: PrivilegeBackendOverride = PrivilegeBackendOverride.DEFAULT,
    val verificationTimeoutMultiplier: Int = 1
) {
    init {
        require(forcedRearDisplayId == null || forcedRearDisplayId > 0) { "Rear display ID must be positive" }
        require(forcedTouchDevicePath == null || forcedTouchDevicePath.startsWith("/dev/input/")) {
            "Touch device path must be under /dev/input"
        }
        require(verificationTimeoutMultiplier in 1..3) { "Verification timeout multiplier must be 1, 2 or 3" }
    }

    companion object {
        @JvmStatic fun resolveDisplayId(
            overrides: LabCompatibilityOverrides,
            candidates: Collection<Int>,
            automaticDisplayId: Int
        ): LabDisplaySelection {
            val forcedId = overrides.forcedRearDisplayId
            return if (forcedId != null && forcedId in candidates) LabDisplaySelection(forcedId, "forced_lab_override")
            else LabDisplaySelection(automaticDisplayId, "automatic_policy")
        }

        @JvmStatic fun resolveTouchDevicePath(
            overrides: LabCompatibilityOverrides,
            candidates: Collection<String>,
            automaticPath: String?
        ): String? = overrides.forcedTouchDevicePath?.takeIf { it in candidates } ?: automaticPath

        @JvmStatic fun resolveInputRouting(overrides: LabCompatibilityOverrides, automatic: InputRouting): InputRouting =
            when (overrides.inputRoutingOverride) {
                InputRoutingOverride.DEFAULT -> automatic
                InputRoutingOverride.FORCE_INPUT_PROXY -> InputRouting.INPUT_PROXY
                InputRoutingOverride.FORCE_DIRECT_TOUCH -> InputRouting.DIRECT_TOUCH
            }

        @JvmStatic fun resolveCastMode(overrides: LabCompatibilityOverrides, automatic: CastMode): CastMode =
            when (overrides.castModeOverride) {
                CastModeOverride.DEFAULT -> automatic
                CastModeOverride.FORCE_DIRECT -> CastMode.DIRECT
                CastModeOverride.FORCE_VIRTUAL -> CastMode.VIRTUAL
            }

        @JvmStatic fun resolveDensityCompat(overrides: LabCompatibilityOverrides, automatic: Boolean): Boolean =
            when (overrides.densityCompatOverride) {
                TriStateOverride.DEFAULT -> automatic
                TriStateOverride.FORCE_ON -> true
                TriStateOverride.FORCE_OFF -> false
            }

        @JvmStatic fun resolveViewport(overrides: LabCompatibilityOverrides, automatic: ViewportMode): ViewportMode =
            when (overrides.viewportOverride) {
                ViewportOverride.DEFAULT -> automatic
                ViewportOverride.FORCE_SAFE_AREA -> ViewportMode.SAFE_AREA
                ViewportOverride.FORCE_FULL_VIEWPORT -> ViewportMode.FULL
            }

        /** Rotation values use Android's 0..3 Surface. FOLLOW_MAIN returns the supplied main rotation. */
        @JvmStatic fun resolveRotation(overrides: LabCompatibilityOverrides, automatic: Int?, mainRotation: Int?): Int? =
            when (overrides.rotationPolicyOverride) {
                RotationPolicyOverride.DEFAULT -> automatic
                RotationPolicyOverride.LOCK_0 -> 0
                RotationPolicyOverride.LOCK_90 -> 1
                RotationPolicyOverride.LOCK_180 -> 2
                RotationPolicyOverride.LOCK_270 -> 3
                RotationPolicyOverride.FOLLOW_MAIN -> mainRotation
            }

        @JvmStatic fun resolvePrivilegeBackend(
            overrides: LabCompatibilityOverrides,
            automatic: PrivilegeBackendChoice,
            shizukuAvailable: Boolean,
            rootAvailable: Boolean
        ): PrivilegeBackendChoice {
            if (!shizukuAvailable || !rootAvailable) return automatic
            return when (overrides.privilegeBackendOverride) {
                PrivilegeBackendOverride.DEFAULT -> automatic
                PrivilegeBackendOverride.PREFER_SHIZUKU -> PrivilegeBackendChoice.SHIZUKU
                PrivilegeBackendOverride.PREFER_ROOT -> PrivilegeBackendChoice.ROOT
            }
        }

        @JvmStatic fun resolveVerificationTimeout(overrides: LabCompatibilityOverrides, baseTimeoutMs: Long): Long {
            require(baseTimeoutMs >= 0) { "Timeout must not be negative" }
            return Math.multiplyExact(baseTimeoutMs, overrides.verificationTimeoutMultiplier.toLong())
        }
    }
}

data class LabDisplaySelection(val displayId: Int, val reason: String)

/** Runtime entry point used by the five guarded hooks. Release builds always resolve to defaults. */
object LabCompatibilityOverridesRuntime {
    @JvmStatic fun current(context: Context): LabCompatibilityOverrides =
        if (BuildConfig.LAB_DIAGNOSTICS) LabOverrideStore(context).current() else LabCompatibilityOverrides()

    @JvmStatic fun isEnabled(): Boolean = BuildConfig.LAB_DIAGNOSTICS
}

interface LabOverrideBackend {
    fun readAll(): Map<String, Any>
    fun replace(values: Map<String, Any>)
    fun clear()
}

class InMemoryLabOverrideBackend : LabOverrideBackend {
    private val values = linkedMapOf<String, Any>()
    override fun readAll(): Map<String, Any> = synchronized(values) { values.toMap() }
    override fun replace(values: Map<String, Any>) = synchronized(this.values) {
        this.values.clear()
        this.values.putAll(values)
    }
    override fun clear() = synchronized(values) { values.clear() }
    fun keys(): Set<String> = synchronized(values) { values.keys.toSet() }
}

class SharedPreferencesLabOverrideBackend(context: Context) : LabOverrideBackend {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun readAll(): Map<String, Any> = preferences.all.mapNotNull { (key, value) ->
        when (value) {
            is String, is Int, is Boolean -> key to value
            else -> null
        }
    }.toMap()

    override fun replace(values: Map<String, Any>) {
        val editor = preferences.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Boolean -> editor.putBoolean(key, value)
                else -> throw IllegalArgumentException("Unsupported override value for $key")
            }
        }
        check(editor.commit()) { "Unable to save lab compatibility overrides" }
    }

    override fun clear() {
        check(preferences.edit().clear().commit()) { "Unable to reset lab compatibility overrides" }
    }

    companion object { const val PREFERENCES_NAME = "remrss_lab_overrides" }
}

class LabOverrideStore(private val backend: LabOverrideBackend) {
    constructor(context: Context) : this(SharedPreferencesLabOverrideBackend(context))

    fun current(): LabCompatibilityOverrides {
        val stored = backend.readAll()
        return LabCompatibilityOverrides(
            forcedRearDisplayId = stored.int("forcedRearDisplayId")?.takeIf { it > 0 },
            forcedTouchDevicePath = stored.string("forcedTouchDevicePath")?.takeIf { it.startsWith("/dev/input/") },
            inputRoutingOverride = stored.enum("inputRoutingOverride", InputRoutingOverride.DEFAULT),
            castModeOverride = stored.enum("castModeOverride", CastModeOverride.DEFAULT),
            densityCompatOverride = stored.enum("densityCompatOverride", TriStateOverride.DEFAULT),
            viewportOverride = stored.enum("viewportOverride", ViewportOverride.DEFAULT),
            rotationPolicyOverride = stored.enum("rotationPolicyOverride", RotationPolicyOverride.DEFAULT),
            privilegeBackendOverride = stored.enum("privilegeBackendOverride", PrivilegeBackendOverride.DEFAULT),
            verificationTimeoutMultiplier = stored.int("verificationTimeoutMultiplier")?.takeIf { it in 1..3 } ?: 1
        )
    }

    fun save(overrides: LabCompatibilityOverrides) {
        val stored = linkedMapOf<String, Any>()
        overrides.forcedRearDisplayId?.let { stored["forcedRearDisplayId"] = it }
        overrides.forcedTouchDevicePath?.let { stored["forcedTouchDevicePath"] = it }
        if (overrides.inputRoutingOverride != InputRoutingOverride.DEFAULT) stored["inputRoutingOverride"] = overrides.inputRoutingOverride.name
        if (overrides.castModeOverride != CastModeOverride.DEFAULT) stored["castModeOverride"] = overrides.castModeOverride.name
        if (overrides.densityCompatOverride != TriStateOverride.DEFAULT) stored["densityCompatOverride"] = overrides.densityCompatOverride.name
        if (overrides.viewportOverride != ViewportOverride.DEFAULT) stored["viewportOverride"] = overrides.viewportOverride.name
        if (overrides.rotationPolicyOverride != RotationPolicyOverride.DEFAULT) stored["rotationPolicyOverride"] = overrides.rotationPolicyOverride.name
        if (overrides.privilegeBackendOverride != PrivilegeBackendOverride.DEFAULT) stored["privilegeBackendOverride"] = overrides.privilegeBackendOverride.name
        if (overrides.verificationTimeoutMultiplier != 1) stored["verificationTimeoutMultiplier"] = overrides.verificationTimeoutMultiplier
        backend.replace(stored)
    }

    fun resetAll() = backend.clear()

    fun activeOverrides(): List<LabOverrideEntry> {
        val value = current()
        return buildList {
            value.forcedRearDisplayId?.let { add(LabOverrideEntry("display", "forcedRearDisplayId", it)) }
            value.forcedTouchDevicePath?.let { add(LabOverrideEntry("input", "forcedTouchDevicePath", it)) }
            if (value.inputRoutingOverride != InputRoutingOverride.DEFAULT) add(LabOverrideEntry("input", "inputRoutingOverride", value.inputRoutingOverride.name))
            if (value.castModeOverride != CastModeOverride.DEFAULT) add(LabOverrideEntry("cast", "castModeOverride", value.castModeOverride.name))
            if (value.densityCompatOverride != TriStateOverride.DEFAULT) add(LabOverrideEntry("cast", "densityCompatOverride", value.densityCompatOverride.name))
            if (value.viewportOverride != ViewportOverride.DEFAULT) add(LabOverrideEntry("cast", "viewportOverride", value.viewportOverride.name))
            if (value.rotationPolicyOverride != RotationPolicyOverride.DEFAULT) add(LabOverrideEntry("rotation", "rotationPolicyOverride", value.rotationPolicyOverride.name))
            if (value.privilegeBackendOverride != PrivilegeBackendOverride.DEFAULT) add(LabOverrideEntry("privilege", "privilegeBackendOverride", value.privilegeBackendOverride.name))
            if (value.verificationTimeoutMultiplier != 1) add(LabOverrideEntry("privilege", "verificationTimeoutMultiplier", value.verificationTimeoutMultiplier))
        }
    }

    private inline fun <reified T : Enum<T>> Map<String, Any>.enum(key: String, default: T): T =
        (this[key] as? String)?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default
    private fun Map<String, Any>.int(key: String): Int? = this[key] as? Int
    private fun Map<String, Any>.string(key: String): String? = this[key] as? String
}

class StoredLabActiveOverridesProvider(private val store: LabOverrideStore) : LabActiveOverridesProvider {
    override fun activeOverrides(): List<LabOverrideEntry> = store.activeOverrides()
}
