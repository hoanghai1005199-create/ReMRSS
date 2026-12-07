package top.zainzh.rearscreen.lab

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

data class LabShareRequest(val file: File, val mimeType: String = "application/zip", val grantReadPermission: Boolean = true)
fun interface ShareDispatcher { fun dispatch(request: LabShareRequest) }

data class LabDownloadResult(val fileName: String, val readablePath: String, val uri: Uri? = null)
fun interface DownloadsSink { fun save(source: File, fileName: String): LabDownloadResult }

class LabBundleDelivery(
    private val shareDispatcher: ShareDispatcher,
    private val downloadsSink: DownloadsSink
) {
    fun share(file: File): LabShareRequest {
        require(file.isFile) { "bundle file does not exist" }
        val request = LabShareRequest(file)
        shareDispatcher.dispatch(request)
        return request
    }

    fun saveToDownloads(file: File): LabDownloadResult {
        require(file.isFile) { "bundle file does not exist" }
        return downloadsSink.save(file, file.name)
    }
}

class AndroidLabShareDispatcher(private val context: Context) : ShareDispatcher {
    override fun dispatch(request: LabShareRequest) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.labbundles", request.file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = request.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            if (request.grantReadPermission) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newUri(context.contentResolver, request.file.name, uri)
        }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

class AndroidDownloadsSink(private val context: Context) : DownloadsSink {
    override fun save(source: File, fileName: String): LabDownloadResult {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ReMRSS-Lab/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values) ?: throw IllegalStateException("Unable to create public download")
        try {
            context.contentResolver.openOutputStream(uri, "w")?.use { output -> source.inputStream().use { it.copyTo(output) } }
                ?: throw IllegalStateException("Unable to open public download")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            if (context.contentResolver.update(uri, values, null, null) == 0) {
                throw IllegalStateException("Unable to publish public download")
            }
            val actualFileName = context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME))
                else null
            } ?: throw IllegalStateException("Unable to read the public download filename")
            return LabDownloadResult(actualFileName, "Download/ReMRSS-Lab/$actualFileName", uri)
        } catch (error: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw error
        }
    }
}
