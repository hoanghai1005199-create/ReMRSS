package top.zainzh.rearscreen

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.zainzh.rearscreen.platform.mods.ModPackageStore

/** The package can be deleted only after the existing wallpaper journal has verified restoration. */
internal object AiRearModWallpaperRecovery {
    suspend fun restoreBeforeUninstall(context: Context, modId: String): Int {
        val installations = AiRearWallpaperInstallations.forApp(context)
        val operationId = java.util.UUID.randomUUID().toString()
        fun recordRestore(
            outcome: FailureDiagnostics.Outcome,
            reason: FailureDiagnostics.Reason,
            stage: FailureDiagnostics.Stage = FailureDiagnostics.Stage.RESTORE,
        ) = FailureDiagnostics.record(context, FailureDiagnostics.Record(operationId,
            System.currentTimeMillis(), FailureDiagnostics.Feature.WALLPAPER,
            FailureDiagnostics.Entry.MOD_INSTALLER, stage, outcome, reason, emptySet()))
        val placements = try {
            withContext(Dispatchers.IO) { installations.forMod(modId) }
        } catch (failure: Exception) {
            recordRestore(FailureDiagnostics.Outcome.FAILED,
                if (failure.message == "WALLPAPER_BACKUP_INCOMPLETE") FailureDiagnostics.Reason.BACKUP_INCOMPLETE
                else FailureDiagnostics.Reason.UNKNOWN, FailureDiagnostics.Stage.BACKUP)
            throw failure
        }
        if (placements.isEmpty()) return 0
        fun connectionRequired() = context.getString(R.string.ai_rear_uninstall_connect)
        if (!AiRearWallpaperSupport.launcherSupported()) {
            recordRestore(FailureDiagnostics.Outcome.REJECTED, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE)
            error(connectionRequired())
        }
        if (!TaskServiceManager.canConnect(context)) {
            recordRestore(FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.SERVICE_DISCONNECTED)
            error(connectionRequired())
        }
        var consumer: ServiceConnection? = null
        return try {
            val remote = withTimeoutOrNull(6_000L) {
                suspendCancellableCoroutine<ITaskService> { waiting ->
                    val request = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            if (waiting.isActive) waiting.resume(ITaskService.Stub.asInterface(binder))
                        }
                        override fun onServiceDisconnected(name: ComponentName) = Unit
                    }
                    consumer = request
                    TaskServiceManager.acquire(context, request)
                }
            } ?: run {
                recordRestore(FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.TIMEOUT)
                error(context.getString(R.string.ai_rear_uninstall_connect))
            }

            val (count, keepStandby) = withContext(Dispatchers.IO) {
                synchronized(AiRearWallpaperInstallations.writeLock) {
                    val prefs = context.getSharedPreferences(AiRearWallpaperBinding.PREFS, Context.MODE_PRIVATE)
                    val connection = AiRearWallpaperConnection(remote)
                    var restoredCount = 0
                    val restored = try {
                        connection.withMutation(context) {
                            installations.restoreMod(modId, connection) {
                                // Journal was detached only after reading back the original payload.
                                prefs.edit().remove(it.bindingKey).remove(it.titleKey).apply()
                                restoredCount++
                                FailureDiagnostics.record(context, FailureDiagnostics.Record(operationId,
                                    System.currentTimeMillis(), FailureDiagnostics.Feature.WALLPAPER,
                                    FailureDiagnostics.Entry.MOD_INSTALLER, FailureDiagnostics.Stage.RESTORE,
                                    FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN,
                                    setOf(FailureDiagnostics.Evidence.BACKUP_CONFIRMED,
                                        FailureDiagnostics.Evidence.WRITE_CONFIRMED,
                                        FailureDiagnostics.Evidence.READ_BACK_CONFIRMED)))
                            }
                        }
                    } catch (failure: Exception) {
                        val reason = when {
                            connection.restoreConflict || failure.message == "WALLPAPER_RESTORE_CONFLICT" -> FailureDiagnostics.Reason.RESTORE_CONFLICT
                            failure is SecurityException -> FailureDiagnostics.Reason.PERMISSION_DENIED
                            failure.message == "CONTROL_SERVICE_DISCONNECTED" -> FailureDiagnostics.Reason.SERVICE_DISCONNECTED
                            failure.message == "WALLPAPER_BACKUP_INCOMPLETE" -> FailureDiagnostics.Reason.BACKUP_INCOMPLETE
                            else -> FailureDiagnostics.Reason.UNKNOWN
                        }
                        val outcome = when {
                            connection.restoreConflict || failure.message == "WALLPAPER_RESTORE_CONFLICT" ||
                                connection.writeRejected -> FailureDiagnostics.Outcome.REJECTED
                            restoredCount > 0 -> FailureDiagnostics.Outcome.PARTIAL
                            connection.writeRequested -> FailureDiagnostics.Outcome.UNCONFIRMED
                            else -> FailureDiagnostics.Outcome.FAILED
                        }
                        FailureDiagnostics.record(context, FailureDiagnostics.Record(operationId,
                            System.currentTimeMillis(), FailureDiagnostics.Feature.WALLPAPER,
                            FailureDiagnostics.Entry.MOD_INSTALLER, FailureDiagnostics.Stage.RESTORE,
                            outcome, reason, buildSet {
                                if (connection.writeConfirmed || restoredCount > 0) add(FailureDiagnostics.Evidence.WRITE_CONFIRMED)
                                if (restoredCount > 0) {
                                    add(FailureDiagnostics.Evidence.BACKUP_CONFIRMED)
                                    add(FailureDiagnostics.Evidence.READ_BACK_CONFIRMED)
                                }
                            }))
                        throw failure
                    }
                    restored to runCatching {
                        installations.hasLiveBinding { ModPackageStore.usableWallpaperTheme(context, it) != null }
                    }.getOrDefault(true)
                }
            }
            if (count > 0 && !keepStandby) RearWallpaperStandby.disarm()
            count
        } finally {
            consumer?.let(TaskServiceManager::release)
        }
    }
}
