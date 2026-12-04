package top.zainzh.rearscreen

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class WallpaperDiagnosticComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun journalConflictAndLostReplyAppearInExistingShareReport() {
        val root = File(compose.activity.cacheDir, "wallpaper-journal-diagnostic").apply {
            deleteRecursively()
            mkdirs()
        }
        val files = AiRearWallpaperFiles(File(root, "theme-manager"))
        val initial = archive("initial")
        val edit = archive("outside-edit")
        val lostReplySlot = "lost-reply"
        val conflictSlot = "restore-conflict"
        val deniedSlot = "permission-denied"
        val invalidSlot = "invalid-format"
        val themeManagerRoot = File(root, "theme-manager")
        createSlot(themeManagerRoot, lostReplySlot, initial)
        createSlot(themeManagerRoot, conflictSlot, initial)
        createSlot(themeManagerRoot, deniedSlot, initial)
        createSlot(themeManagerRoot, invalidSlot, archiveWithoutAiCarrier())
        val service = FakeWallpaperService(files)
        val viewport = AiRearWallpaperArchive.Viewport(976, 596, 296, 12, 0, 10)
        val component = "example.app/example.app.MainActivity"
        val grid = AiRearGrid().bind(0, component)
        val appBadges = mapOf(component to AiRearWallpaperArchive.Badge("Example app", byteArrayOf(1)))
        val activation = AiRearWallpaperArchive.Activation(BuildConfig.APPLICATION_ID,
            AiRearWallpaperActivationActivity::class.java.name, "0123456789abcdef0123456789abcdef")
        val renderer = AiRearWallpaperJournal.Renderer { original, destination ->
            AiRearWallpaperArchive.write(original, destination, viewport, grid, appBadges,
                AiRearWallpaperArchive.Badge("All"), null, activation)
        }

        val conflictRoot = File(root, "conflict-journal")
        val setupConnection = AiRearWallpaperConnection(service) { true }
        AiRearWallpaperJournal(conflictRoot, setupConnection).apply(conflictSlot, renderer)
        File(File(themeManagerRoot, conflictSlot), "rearscreen").writeBytes(edit)

        val conflictOperation = UUID.randomUUID().toString()
        val restoreConnection = AiRearWallpaperConnection(service) { true }
        val restoreState = AiRearWallpaperJournal(conflictRoot, restoreConnection).restore()
        assertEquals(AiRearWallpaperJournal.State.CONFLICT, restoreState)
        assertTrue("an explicit restore refusal is a known conflict", restoreConnection.restoreConflict)
        val stillEdited = ByteArrayOutputStream().also { files.copy(conflictSlot, false, it) }.toByteArray()
        assertArrayEquals("recovery must preserve the user's later edit", edit, stillEdited)
        FailureDiagnostics.recordWallpaperTransaction(compose.activity.applicationContext, conflictOperation,
            FailureDiagnostics.Entry.WALLPAPER_STUDIO, restoring = true, connection = restoreConnection,
            succeeded = false, readBackConfirmed = false)

        val lostOperation = UUID.randomUUID().toString()
        val lostConnection = AiRearWallpaperConnection(service) { true }
        val lostJournal = AiRearWallpaperJournal(File(root, "lost-journal"), lostConnection)
        service.loseNextReplaceReply = true
        try {
            lostJournal.apply(lostReplySlot, renderer)
            throw AssertionError("the fake service must lose the replace reply")
        } catch (_: RemoteException) {
            // The fake service performed the atomic replace before dropping its reply.
        }
        assertTrue(lostConnection.writeRequested)
        assertTrue("backup evidence begins only after the journal is atomically published", lostConnection.backupConfirmed)
        assertFalse("the lost reply cannot be upgraded to a confirmed write", lostConnection.writeConfirmed)
        FailureDiagnostics.recordWallpaperTransaction(compose.activity.applicationContext, lostOperation,
            FailureDiagnostics.Entry.WALLPAPER_STUDIO, restoring = false, connection = lostConnection,
            succeeded = false, readBackConfirmed = false)
        assertEquals("diagnostic recording must not promote the lost reply to confirmed",
            AiRearWallpaperJournal.State.APPLIED, lostJournal.state())

        val deniedOperation = UUID.randomUUID().toString()
        val deniedConnection = AiRearWallpaperConnection(service) { true }
        val deniedBefore = ByteArrayOutputStream().also { files.copy(deniedSlot, false, it) }.toByteArray()
        service.denyNextWrite = true
        try {
            AiRearWallpaperJournal(File(root, "denied-journal"), deniedConnection).apply(deniedSlot, renderer)
            throw AssertionError("the fake service must reject before writing")
        } catch (_: SecurityException) { }
        assertTrue(deniedConnection.writePermissionDenied)
        assertTrue(deniedConnection.backupConfirmed)
        assertArrayEquals(deniedBefore, ByteArrayOutputStream().also { files.copy(deniedSlot, false, it) }.toByteArray())
        FailureDiagnostics.recordWallpaperTransaction(compose.activity.applicationContext, deniedOperation,
            FailureDiagnostics.Entry.WALLPAPER_STUDIO, restoring = false, connection = deniedConnection,
            succeeded = false, readBackConfirmed = false)

        val invalidOperation = UUID.randomUUID().toString()
        val invalidConnection = AiRearWallpaperConnection(service) { true }
        var unsupportedArchive = false
        try {
            AiRearWallpaperJournal(File(root, "invalid-journal"), invalidConnection).apply(invalidSlot, renderer)
            throw AssertionError("the invalid source must fail archive validation before journal publication")
        } catch (failure: Exception) {
            unsupportedArchive = FailureDiagnostics.unsupportedWallpaperFormat(failure) != null
            assertTrue("archive validation should return the typed unsupported-format result", unsupportedArchive)
        }
        assertFalse(invalidConnection.backupConfirmed)
        FailureDiagnostics.recordWallpaperTransaction(compose.activity.applicationContext, invalidOperation,
            FailureDiagnostics.Entry.WALLPAPER_STUDIO, restoring = false, connection = invalidConnection,
            succeeded = false, readBackConfirmed = false, unsupportedArchive = unsupportedArchive)

        val incompleteOperation = UUID.randomUUID().toString()
        val incompleteRoot = File(root, "incomplete-journal").apply { mkdirs() }
        File(incompleteRoot, "active").mkdirs() // A published active directory missing its slot is incomplete.
        val incompleteConnection = AiRearWallpaperConnection(service) { true }
        var backupIncomplete = false
        try {
            AiRearWallpaperJournal(incompleteRoot, incompleteConnection).restore()
            throw AssertionError("restore must reject an incomplete active journal")
        } catch (failure: Exception) {
            backupIncomplete = FailureDiagnostics.wallpaperBackupIncomplete(failure)
            assertTrue("restore should preserve the typed backup-incomplete result", backupIncomplete)
        }
        FailureDiagnostics.recordWallpaperTransaction(compose.activity.applicationContext, incompleteOperation,
            FailureDiagnostics.Entry.WALLPAPER_STUDIO, restoring = true, connection = incompleteConnection,
            succeeded = false, readBackConfirmed = false, backupIncomplete = backupIncomplete)

        val report = DiagnosticsReportUi(compose, compose.activity).openAndShareReport()
        val reportText = report.toString()
        val records = report.getJSONObject("failureRecords").getJSONArray("records")
        val conflict = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == conflictOperation }
        assertEquals("restore", conflict.getString("stage"))
        assertEquals("rejected", conflict.getString("outcome"))
        assertEquals("restore_conflict", conflict.getString("reason"))

        val lost = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == lostOperation }
        val denied = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == deniedOperation }
        assertEquals("permission_denied", denied.getString("reason"))
        assertEquals("rejected", denied.getString("outcome"))
        assertTrue((0 until denied.getJSONArray("evidence").length())
            .map(denied.getJSONArray("evidence")::getString).contains("source_not_written"))
        val invalid = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == invalidOperation }
        assertEquals("unsupported_archive", invalid.getString("reason"))
        assertEquals("rejected", invalid.getString("outcome"))
        assertTrue((0 until invalid.getJSONArray("evidence").length())
            .map(invalid.getJSONArray("evidence")::getString).contains("source_not_written"))
        assertFalse((0 until invalid.getJSONArray("evidence").length())
            .map(invalid.getJSONArray("evidence")::getString).contains("backup_confirmed"))
        val incomplete = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == incompleteOperation }
        assertEquals("backup_incomplete", incomplete.getString("reason"))
        assertEquals("failed", incomplete.getString("outcome"))
        assertFalse((0 until incomplete.getJSONArray("evidence").length())
            .map(incomplete.getJSONArray("evidence")::getString).contains("backup_confirmed"))
        assertEquals("write", lost.getString("stage"))
        assertEquals("unconfirmed", lost.getString("outcome"))
        assertTrue((0 until lost.getJSONArray("evidence").length())
            .map(lost.getJSONArray("evidence")::getString).contains("backup_confirmed"))
        assertFalse((0 until lost.getJSONArray("evidence").length())
            .map(lost.getJSONArray("evidence")::getString).contains("write_confirmed"))
        assertFalse(reportText.contains(root.absolutePath))

        assertEquals("unconfirmed", (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == lostOperation }.getString("outcome"))
        root.deleteRecursively()
    }

    private fun createSlot(themeManagerRoot: File, id: String, bytes: ByteArray) {
        val slot = File(themeManagerRoot, id)
        check(slot.mkdirs())
        File(slot, "rearscreen").writeBytes(bytes)
        File(slot, "description.xml").writeText("<theme><resourceType>rearscreen</resourceType><title>Test</title></theme>")
    }

    private fun archive(label: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.xml"))
            zip.write("<Widget version=\"2\" screenWidth=\"1080\" useVariableUpdater=\"DateTime.Minute\"><Var name=\"aiOriginal\" expression=\"1\"/><Video x=\"0\" src=\"assets/ai/ai.mp4\"/></Widget>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("var_config.xml"))
            zip.write("<WidgetConfig/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("strings/strings.xml"))
            zip.write("<resources/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/ai/ai.mp4"))
            zip.write(byteArrayOf(1, 3, 5, label.length.toByte()))
            zip.closeEntry()
        }
    }.toByteArray()

    private fun archiveWithoutAiCarrier(): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.xml"))
            zip.write("<Widget version=\"2\" screenWidth=\"1080\"></Widget>".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private class FakeWallpaperService(private val files: AiRearWallpaperFiles) : ITaskService.Default() {
        var loseNextReplaceReply = false
        var denyNextWrite = false

        override fun copyAiRearWallpaper(id: String, thumbnail: Boolean, destination: ParcelFileDescriptor): String {
            val output = FileOutputStream(destination.fileDescriptor)
            val kind = files.copy(id, thumbnail, output)
            output.flush()
            return kind
        }

        override fun replaceAiRearWallpaper(
            id: String,
            original: ParcelFileDescriptor,
            replacement: ParcelFileDescriptor,
        ) {
            if (denyNextWrite) {
                denyNextWrite = false
                throw SecurityException("permission denied")
            }
            files.replace(id, FileInputStream(original.fileDescriptor), FileInputStream(replacement.fileDescriptor))
            if (loseNextReplaceReply) {
                loseNextReplaceReply = false
                throw RemoteException()
            }
        }

        override fun restoreAiRearWallpaper(
            id: String,
            applied: ParcelFileDescriptor,
            original: ParcelFileDescriptor,
        ): Boolean = files.restore(id, FileInputStream(applied.fileDescriptor),
            FileInputStream(original.fileDescriptor))
    }
}
