package top.zainzh.rearscreen

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
        val themeManagerRoot = File(root, "theme-manager")
        createSlot(themeManagerRoot, lostReplySlot, initial)
        createSlot(themeManagerRoot, conflictSlot, initial)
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
        val installed = ByteArrayOutputStream().also { files.copy(conflictSlot, false, it) }.toByteArray()
        files.replace(conflictSlot, ByteArrayInputStream(installed), ByteArrayInputStream(edit))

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
        assertFalse("the lost reply cannot be upgraded to a confirmed write", lostConnection.writeConfirmed)
        FailureDiagnostics.recordWallpaperTransaction(compose.activity.applicationContext, lostOperation,
            FailureDiagnostics.Entry.WALLPAPER_STUDIO, restoring = false, connection = lostConnection,
            succeeded = false, readBackConfirmed = false)
        assertEquals("diagnostic recording must not promote the lost reply to confirmed",
            AiRearWallpaperJournal.State.APPLIED, lostJournal.state())

        openReport()
        compose.onNodeWithText(compose.activity.getString(R.string.compat_share)).assertIsDisplayed().performClick()
        val reportFile = File(compose.activity.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        compose.waitUntil(5_000) { reportFile.isFile }
        val reportText = reportFile.readText()
        val records = JSONObject(reportText).getJSONObject("failureRecords").getJSONArray("records")
        val conflict = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == conflictOperation }
        assertEquals("restore", conflict.getString("stage"))
        assertEquals("rejected", conflict.getString("outcome"))
        assertEquals("restore_conflict", conflict.getString("reason"))

        val lost = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == lostOperation }
        assertEquals("write", lost.getString("stage"))
        assertEquals("unconfirmed", lost.getString("outcome"))
        assertTrue((0 until lost.getJSONArray("evidence").length())
            .map(lost.getJSONArray("evidence")::getString).contains("backup_confirmed"))
        assertFalse((0 until lost.getJSONArray("evidence").length())
            .map(lost.getJSONArray("evidence")::getString).contains("write_confirmed"))
        assertFalse(reportText.contains(root.absolutePath))

        val uri = androidx.core.content.FileProvider.getUriForFile(compose.activity,
            "${BuildConfig.APPLICATION_ID}.updates", reportFile)
        compose.activity.contentResolver.openInputStream(uri).use { input ->
            assertTrue(input != null)
            assertEquals("unconfirmed", JSONObject(input!!.bufferedReader().readText())
                .getJSONObject("failureRecords").getJSONArray("records").let { events ->
                    (0 until events.length()).map(events::getJSONObject)
                        .first { it.getString("operationId") == lostOperation }.getString("outcome")
                })
        }
        root.deleteRecursively()
    }

    private fun openReport() {
        compose.onNodeWithContentDescription(NativeStrings.get(compose.activity, "nav_settings")).performClick()
        compose.onNodeWithTag("settings_list")
            .performScrollToNode(hasText(NativeStrings.get(compose.activity, "diagnostics")))
        compose.onNodeWithText(NativeStrings.get(compose.activity, "diagnostics")).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(compose.activity.getString(R.string.compat_share))
                .fetchSemanticsNodes().isNotEmpty()
        }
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

    private class FakeWallpaperService(private val files: AiRearWallpaperFiles) : ITaskService.Default() {
        var loseNextReplaceReply = false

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
