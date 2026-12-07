package top.zainzh.rearscreen.lab

import android.content.Context
import android.content.pm.PackageManager
import top.zainzh.rearscreen.TaskServiceManager

enum class FormalReleasePackageState {
    NOT_INSTALLED,
    ENABLED,
    DISABLED
}

fun interface FormalReleasePackageInspector {
    fun currentState(): FormalReleasePackageState
}

data class PersistedFormalReleaseIsolation(
    val isolated: Boolean = false,
    val wasEnabledBefore: Boolean? = null,
    val restoredAfterCapture: Boolean? = null
)

interface FormalReleaseIsolationStateStore {
    fun load(): PersistedFormalReleaseIsolation
    fun save(state: PersistedFormalReleaseIsolation)
}

class AndroidFormalReleaseIsolationStateStore(context: Context) : FormalReleaseIsolationStateStore {
    private val preferences = context.applicationContext
        .getSharedPreferences("lab_release_isolation", Context.MODE_PRIVATE)

    override fun load(): PersistedFormalReleaseIsolation = PersistedFormalReleaseIsolation(
        isolated = preferences.getBoolean(KEY_ISOLATED, false),
        wasEnabledBefore = preferences.getNullableBoolean(KEY_WAS_ENABLED_BEFORE),
        restoredAfterCapture = preferences.getNullableBoolean(KEY_RESTORED_AFTER_CAPTURE)
    )

    override fun save(state: PersistedFormalReleaseIsolation) {
        val editor = preferences.edit()
        editor.putBoolean(KEY_ISOLATED, state.isolated)
        editor.putNullableBoolean(KEY_WAS_ENABLED_BEFORE, state.wasEnabledBefore)
        editor.putNullableBoolean(KEY_RESTORED_AFTER_CAPTURE, state.restoredAfterCapture)
        editor.apply()
    }

    private fun android.content.SharedPreferences.getNullableBoolean(key: String): Boolean? =
        if (contains(key)) getBoolean(key, false) else null

    private fun android.content.SharedPreferences.Editor.putNullableBoolean(key: String, value: Boolean?) {
        if (value == null) remove(key) else putBoolean(key, value)
    }

    private companion object {
        const val KEY_ISOLATED = "isolated"
        const val KEY_WAS_ENABLED_BEFORE = "was_enabled_before"
        const val KEY_RESTORED_AFTER_CAPTURE = "restored_after_capture"
    }
}

class AndroidFormalReleasePackageInspector(context: Context) : FormalReleasePackageInspector {
    private val packageManager = context.packageManager

    @Suppress("DEPRECATION")
    override fun currentState(): FormalReleasePackageState {
        val applicationInfo = try {
            packageManager.getApplicationInfo(FORMAL_PACKAGE_NAME, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return FormalReleasePackageState.NOT_INSTALLED
        }

        val enabledSetting = packageManager.getApplicationEnabledSetting(FORMAL_PACKAGE_NAME)
        val explicitlyDisabled = enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
        val enabled = when {
            explicitlyDisabled -> false
            enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> applicationInfo.enabled
        }
        return if (enabled) FormalReleasePackageState.ENABLED else FormalReleasePackageState.DISABLED
    }
}

interface FormalReleaseIsolationExecutor {
    fun isPrivilegedConnected(): Boolean
    fun disableFormalRelease(): Boolean
    fun enableFormalRelease(): Boolean
}

class TaskServiceFormalReleaseIsolationExecutor : FormalReleaseIsolationExecutor {
    override fun isPrivilegedConnected(): Boolean = TaskServiceManager.isConnectedForLab()
    override fun disableFormalRelease(): Boolean = TaskServiceManager.setFormalReleaseEnabledForLab(false)
    override fun enableFormalRelease(): Boolean = TaskServiceManager.setFormalReleaseEnabledForLab(true)
}

data class LabReleaseIsolationSnapshot(
    val formalPackageName: String = FORMAL_PACKAGE_NAME,
    val installed: Boolean,
    val formalEnabled: Boolean,
    val privilegedConnected: Boolean,
    val isolated: Boolean,
    val wasEnabledBefore: Boolean?,
    val restoredAfterCapture: Boolean?,
    val mode: String,
    val showConflictWarningBanner: Boolean,
    val showPersistentRestoreBanner: Boolean,
    val canToggleIsolation: Boolean,
    val lastError: String?
)

class LabReleaseIsolationController(
    private val packageInspector: FormalReleasePackageInspector,
    private val executor: FormalReleaseIsolationExecutor,
    private val stateStore: FormalReleaseIsolationStateStore = InMemoryFormalReleaseIsolationStateStore()
) : LabReleaseIsolationProvider {
    private var persistedState = stateStore.load()
    private var lastError: String? = null

    constructor(context: Context) : this(
        AndroidFormalReleasePackageInspector(context),
        TaskServiceFormalReleaseIsolationExecutor(),
        AndroidFormalReleaseIsolationStateStore(context)
    )

    @Synchronized
    fun refresh(): LabReleaseIsolationSnapshot {
        val packageState = try {
            packageInspector.currentState()
        } catch (error: Exception) {
            lastError = error.javaClass.simpleName
            if (persistedState.isolated) FormalReleasePackageState.DISABLED
            else FormalReleasePackageState.NOT_INSTALLED
        }
        val privilegedConnected = try {
            executor.isPrivilegedConnected()
        } catch (error: Exception) {
            lastError = error.javaClass.simpleName
            false
        }

        if (packageState != FormalReleasePackageState.DISABLED && persistedState.isolated) {
            persistedState = persistedState.copy(isolated = false)
            stateStore.save(persistedState)
        }
        val installed = packageState != FormalReleasePackageState.NOT_INSTALLED
        val formalEnabled = packageState == FormalReleasePackageState.ENABLED
        val isIsolated = installed && persistedState.isolated && packageState == FormalReleasePackageState.DISABLED
        val mode = when {
            isIsolated -> MODE_PM_DISABLE_USER
            formalEnabled && !privilegedConnected -> MODE_CONFLICT_WARN_ONLY
            else -> MODE_NONE
        }
        return LabReleaseIsolationSnapshot(
            formalPackageName = FORMAL_PACKAGE_NAME,
            installed = installed,
            formalEnabled = formalEnabled,
            privilegedConnected = privilegedConnected,
            isolated = isIsolated,
            wasEnabledBefore = persistedState.wasEnabledBefore,
            restoredAfterCapture = persistedState.restoredAfterCapture,
            mode = mode,
            showConflictWarningBanner = formalEnabled && !privilegedConnected,
            showPersistentRestoreBanner = isIsolated,
            canToggleIsolation = installed && privilegedConnected,
            lastError = lastError
        )
    }

    @Synchronized
    fun enableIsolation(confirmed: Boolean): LabReleaseIsolationSnapshot {
        var current = refresh()
        if (!confirmed) {
            lastError = "需要确认后才能隔离正式版"
            return refresh()
        }
        if (!current.installed) {
            lastError = "正式版未安装"
            return refresh()
        }
        if (!current.privilegedConnected) {
            lastError = "请先连接 Shizuku 或 Root"
            return refresh()
        }
        if (!current.formalEnabled) {
            lastError = "正式版当前已停用，未由联调版隔离"
            return refresh()
        }

        val previousState = persistedState
        persistedState = PersistedFormalReleaseIsolation(
            isolated = true,
            wasEnabledBefore = true,
            restoredAfterCapture = null
        )
        stateStore.save(persistedState)
        val disabled = try {
            executor.disableFormalRelease()
        } catch (error: Exception) {
            lastError = error.javaClass.simpleName
            false
        }
        current = refresh()
        if (disabled && !current.formalEnabled && current.installed) {
            lastError = null
        } else {
            if (current.formalEnabled || !current.installed) {
                persistedState = previousState
                stateStore.save(persistedState)
            }
            lastError = lastError ?: "停用正式版失败"
        }
        return refresh()
    }

    @Synchronized
    fun restoreFormalRelease(): LabReleaseIsolationSnapshot {
        val current = refresh()
        if (!current.installed) {
            lastError = "正式版未安装"
            return refresh()
        }
        if (!current.privilegedConnected) {
            lastError = "请先连接 Shizuku 或 Root"
            return refresh()
        }
        if (!current.isolated) {
            lastError = "正式版未处于联调隔离状态"
            return refresh()
        }

        val enabled = try {
            executor.enableFormalRelease()
        } catch (error: Exception) {
            lastError = error.javaClass.simpleName
            false
        }
        val after = refresh()
        if (enabled && after.formalEnabled) {
            persistedState = persistedState.copy(isolated = false, restoredAfterCapture = true)
            stateStore.save(persistedState)
            lastError = null
        } else {
            lastError = lastError ?: "恢复正式版失败"
        }
        return refresh()
    }

    @Synchronized
    fun onBundleExported(): Boolean = refresh().isolated

    override fun currentState(): LabReleaseIsolationState = refresh().let { snapshot ->
        LabReleaseIsolationState(
            formalPackageName = snapshot.formalPackageName,
            installed = snapshot.installed,
            isolated = snapshot.isolated,
            wasEnabledBefore = snapshot.wasEnabledBefore,
            restoredAfterCapture = snapshot.restoredAfterCapture,
            mode = snapshot.mode
        )
    }

    companion object {
        const val MODE_NONE = "NONE"
        const val MODE_PM_DISABLE_USER = "PM_DISABLE_USER"
        const val MODE_CONFLICT_WARN_ONLY = "CONFLICT_WARN_ONLY"
    }
}

class InMemoryFormalReleaseIsolationStateStore(
    private var state: PersistedFormalReleaseIsolation = PersistedFormalReleaseIsolation()
) : FormalReleaseIsolationStateStore {
    override fun load() = state
    override fun save(state: PersistedFormalReleaseIsolation) { this.state = state }
}
