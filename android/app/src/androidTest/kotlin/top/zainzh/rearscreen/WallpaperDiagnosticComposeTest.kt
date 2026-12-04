package top.zainzh.rearscreen

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class WallpaperDiagnosticComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun rejectedWallpaperArchiveUsesExistingShareAndFileProviderContract() {
        val operationId = "00000000-0000-0000-0000-000000000202"
        val candidate = File(compose.activity.cacheDir, "wallpaper-diagnostic-rejected.zip")
        ZipOutputStream(candidate.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.xml"))
            zip.write("<Widget/>".toByteArray())
            zip.closeEntry()
        }
        val original = candidate.readBytes()
        val failure = org.junit.Assert.assertThrows(AiRearWallpaperArchive.UnsupportedFormat::class.java) {
            AiRearWallpaperArchive.write(candidate, ByteArrayOutputStream(),
                AiRearWallpaperArchive.Viewport(976, 596, 0, 0, 0, 0),
                AiRearGrid().bind(0, "example.app/example.app.MainActivity"), emptyMap(),
                AiRearWallpaperArchive.Badge("All"), null,
                AiRearWallpaperArchive.Activation(BuildConfig.APPLICATION_ID,
                    AiRearWallpaperActivationActivity::class.java.name, "0123456789abcdef0123456789abcdef"))
        }
        assertTrue(FailureDiagnostics.recordWallpaperFormatRejected(
            compose.activity.applicationContext, operationId, failure))
        assertTrue("pre-write format rejection must preserve the source", original.contentEquals(candidate.readBytes()))
        candidate.delete()

        compose.onNodeWithContentDescription(NativeStrings.get(compose.activity, "nav_settings")).performClick()
        val settings = compose.onNodeWithTag("settings_list")
        settings.performScrollToNode(hasText(NativeStrings.get(compose.activity, "diagnostics")))
        compose.onNodeWithText(NativeStrings.get(compose.activity, "diagnostics")).performClick()
        val share = compose.activity.getString(R.string.compat_share)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(share).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(share).performClick()
        val reportFile = File(compose.activity.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        compose.waitUntil(5_000) { reportFile.isFile }
        val report = JSONObject(reportFile.readText())
        val failures = report.getJSONObject("failureRecords").getJSONArray("records")
        val event = (0 until failures.length()).map(failures::getJSONObject)
            .first { it.getString("operationId") == operationId }
        assertEquals("wallpaper", event.getString("feature"))
        assertEquals("candidate_format_validation", event.getString("stage"))
        assertEquals("rejected", event.getString("outcome"))
        assertEquals("unsupported_archive", event.getString("reason"))
        assertTrue((0 until event.getJSONArray("evidence").length())
            .map(event.getJSONArray("evidence")::getString).contains("source_not_written"))
        assertFalse(reportFile.readText().contains(candidate.name))
        val uri = androidx.core.content.FileProvider.getUriForFile(compose.activity,
            "${BuildConfig.APPLICATION_ID}.updates", reportFile)
        compose.activity.contentResolver.openInputStream(uri).use { input ->
            assertTrue("the existing provider URI must expose the generated report", input != null)
            assertEquals(operationId, JSONObject(input!!.bufferedReader().readText())
                .getJSONObject("failureRecords").getJSONArray("records").let { events ->
                    (0 until events.length()).map(events::getJSONObject)
                        .first { it.getString("operationId") == operationId }.getString("operationId")
                })
        }
    }
}
