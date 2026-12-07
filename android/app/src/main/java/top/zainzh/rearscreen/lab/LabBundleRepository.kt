package top.zainzh.rearscreen.lab

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

data class LabStoredBundle(
    val file: File,
    val fileName: String,
    val createdAtMillis: Long,
    val sizeBytes: Long,
    val captureMode: String?,
    val deviceModel: String?
)

class LabBundleRepository(private val directory: File, private val maxBundles: Int = 5) {
    init { require(maxBundles > 0) }

    @Synchronized
    fun store(source: File, fileName: String = source.name): LabStoredBundle {
        require(source.isFile && source.extension.equals("zip", ignoreCase = true)) { "source must be a ZIP file" }
        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\').let {
            if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip"
        }
        require(safeName.isNotBlank() && safeName != ".zip") { "fileName must be non-empty" }
        directory.mkdirs()
        val destination = File(directory, safeName)
        if (source.canonicalFile != destination.canonicalFile) {
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        trimOldBundles()
        return metadata(destination)
    }

    @Synchronized
    fun listRecent(): List<LabStoredBundle> {
        directory.mkdirs()
        trimOldBundles()
        return zipFiles().sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .take(maxBundles).map(::metadata)
    }

    @Synchronized
    fun delete(fileName: String): Boolean {
        val safeName = File(fileName).name
        if (!safeName.equals(fileName, ignoreCase = true)) return false
        return File(directory, safeName).takeIf { it.extension.equals("zip", true) && it.parentFile == directory }?.delete() ?: false
    }

    private fun trimOldBundles() {
        zipFiles().sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .drop(maxBundles).forEach(File::delete)
    }

    private fun zipFiles() = directory.listFiles()?.filter { it.isFile && it.extension.equals("zip", true) }.orEmpty()

    private fun metadata(file: File): LabStoredBundle {
        var captureMode: String? = null
        var deviceModel: String? = null
        runCatching {
            ZipFile(file).use { zip ->
                val manifest = zip.getEntry("manifest.json") ?: return@use
                val json = zip.getInputStream(manifest).bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
                captureMode = json.optString("captureMode").takeIf(String::isNotBlank)
                deviceModel = json.optJSONObject("device")?.optString("model")?.takeIf(String::isNotBlank)
            }
        }
        return LabStoredBundle(file, file.name, file.lastModified(), file.length(), captureMode, deviceModel)
    }
}
