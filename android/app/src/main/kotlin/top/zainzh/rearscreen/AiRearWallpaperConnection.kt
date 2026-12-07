package top.zainzh.rearscreen

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/** Only the dedicated operations are exposed to the editor. */
internal class AiRearWallpaperConnection(
    private val remote: ITaskService,
    private val isCurrentService: (ITaskService) -> Boolean = {
        TaskServiceManager.isConnectedServiceCurrent(it) ||
            BuildConfig.DEBUG && DebugDiagnosticsBinderFixture.isWallpaperEditorService(it)
    },
) : AiRearWallpaperJournal.Store {
    var backupConfirmed = false
        private set
    var writeRequested = false
        private set
    var writeConfirmed = false
        private set
    var writePermissionDenied = false
        private set
    var adoptionRejected = false
        private set
    var adoptionRejectionReason = FailureDiagnostics.Reason.UNKNOWN
        private set
    var prewriteRejectionReason: FailureDiagnostics.Reason? = null
        private set
    var restoreConflict = false
        private set

    private fun requireCurrent() {
        if (!isCurrentService(remote)) throw IOException("CONTROL_SERVICE_DISCONNECTED")
    }

    fun <T> withMutation(context: Context, operation: () -> T): T {
        PrivilegeOperations.begin()
        try {
            if (!AiRearWallpaperSupport.launcherReady(context)) throw IOException("CONTROL_SERVICE_DISCONNECTED")
            requireCurrent()
            return operation()
        } finally {
            PrivilegeOperations.end()
        }
    }

    override fun readArchive(id: String, destination: File) {
        write(id, false, destination)
    }

    override fun backupPublished() { backupConfirmed = true }

    fun write(id: String, thumbnail: Boolean, destination: File): String =
        ParcelFileDescriptor.open(destination, ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE).use {
            remote.copyAiRearWallpaper(id, thumbnail, it)
        }

    fun inspectReplacement(id: String): String? {
        requireCurrent()
        return try {
            remote.inspectAiRearWallpaperReplacement(id, null).takeIf(String::isNotEmpty)
        } catch (failure: Exception) {
            prewriteRejectionReason = FailureDiagnostics.wallpaperPrewriteReason(failure)
            throw failure
        }
    }

    override fun readOriginalForAdoption(id: String, ticket: String, destination: File) {
        requireCurrent()
        ParcelFileDescriptor.open(destination, ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE).use {
            val currentTicket = try {
                remote.inspectAiRearWallpaperReplacement(id, it)
            } catch (failure: Exception) {
                prewriteRejectionReason = FailureDiagnostics.wallpaperPrewriteReason(failure)
                throw failure
            }
            if (currentTicket != ticket) {
                prewriteRejectionReason = FailureDiagnostics.Reason.VALIDATION_FAILED
                throw IOException("WALLPAPER_ADOPTION_CHANGED")
            }
        }
    }

    override fun adoptArchive(id: String, ticket: String, original: File, replacement: File): String {
        requireCurrent()
        return ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY).use { expected ->
            ParcelFileDescriptor.open(replacement, ParcelFileDescriptor.MODE_READ_ONLY).use { candidate ->
                writeRequested = true
                val rejection = try {
                    remote.adoptAiRearWallpaper(id, ticket, expected, candidate)
                } catch (denied: SecurityException) {
                    // TaskService enforces its caller permission before touching the source archive.
                    writePermissionDenied = true
                    throw denied
                }
                if (rejection.isEmpty()) {
                    writeConfirmed = true
                } else {
                    // This AIDL method's non-empty response is an explicit pre-move rejection.
                    adoptionRejected = true
                    adoptionRejectionReason = when (rejection) {
                        "WALLPAPER_ADOPTION_CHANGED" -> FailureDiagnostics.Reason.VALIDATION_FAILED
                        "WALLPAPER_ADOPTION_NOT_WRITTEN" -> FailureDiagnostics.Reason.STORAGE_FAILED
                        else -> FailureDiagnostics.Reason.UNKNOWN
                    }
                }
                rejection
            }
        }
    }

    override fun replaceArchive(id: String, original: File, replacement: File) {
        requireCurrent()
        ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY).use { expected ->
            ParcelFileDescriptor.open(replacement, ParcelFileDescriptor.MODE_READ_ONLY).use { candidate ->
                writeRequested = true
                try {
                    remote.replaceAiRearWallpaper(id, expected, candidate)
                } catch (denied: SecurityException) {
                    // The service contract checks the caller before entering the write operation.
                    writePermissionDenied = true
                    throw denied
                }
                writeConfirmed = true
            }
        }
    }
    override fun restoreArchive(id: String, applied: File, original: File): Boolean {
        requireCurrent()
        return ParcelFileDescriptor.open(applied, ParcelFileDescriptor.MODE_READ_ONLY).use { installed ->
            ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY).use { preimage ->
                writeRequested = true
                val restored = try {
                    remote.restoreAiRearWallpaper(id, installed, preimage)
                } catch (denied: SecurityException) {
                    writePermissionDenied = true
                    throw denied
                }
                if (restored) writeConfirmed = true else restoreConflict = true
                restored
            }
        }
    }
}
