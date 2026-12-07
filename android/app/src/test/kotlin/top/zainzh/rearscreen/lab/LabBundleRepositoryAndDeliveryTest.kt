package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LabBundleRepositoryAndDeliveryTest {
    @Test fun listingPrunesOverflowAlreadyPresentInStorage() {
        val root = Files.createTempDirectory("lab-legacy-overflow").toFile()
        val directory = File(root, "bundles").apply { mkdirs() }
        (1..6).forEach { index ->
            val file = File(directory, "bundle-$index.zip")
            writeSampleZip(file, "model-$index")
            file.setLastModified(index * 10_000L)
        }

        val recent = LabBundleRepository(directory).listRecent()

        assertEquals(5, recent.size)
        assertFalse(File(directory, "bundle-1.zip").exists())
    }

    @Test fun repositoryKeepsNewestFiveAndSupportsDeletionAndReshare() {
        val root = Files.createTempDirectory("lab-repository").toFile()
        val repository = LabBundleRepository(File(root, "bundles"))
        val stored = (1..6).map { index ->
            val source = File(root, "bundle-$index.zip")
            writeSampleZip(source, "model-$index")
            source.setLastModified(index * 10_000L)
            repository.store(source)
        }

        val recent = repository.listRecent()
        assertEquals(5, recent.size)
        assertEquals("bundle-6.zip", recent.first().fileName)
        assertEquals("model-6", recent.first().deviceModel)
        assertFalse(File(root, "bundles/bundle-1.zip").exists())
        assertTrue(repository.delete("bundle-3.zip"))
        assertEquals(4, repository.listRecent().size)

        val shared = mutableListOf<LabShareRequest>()
        val downloads = mutableListOf<String>()
        val delivery = LabBundleDelivery(
            ShareDispatcher { shared += it },
            DownloadsSink { _, name -> downloads += name; LabDownloadResult(name, "Download/ReMRSS-Lab/$name") }
        )
        val result = delivery.share(recent.first().file)
        assertEquals("application/zip", result.mimeType)
        assertTrue(result.grantReadPermission)
        assertEquals(1, shared.size)
        assertEquals("Download/ReMRSS-Lab/bundle-6.zip", delivery.saveToDownloads(recent.first().file).readablePath)
        assertEquals(listOf("bundle-6.zip"), downloads)
    }

    @Test fun githubSummaryIsSanitizedOfflineTextAndDoesNotIncludeArchiveOrCredentials() {
        val draft = LabBundleDraft(
            captureMode = "DEVICE_PROBE", timeWindow = LabTimeWindow("2026-12-07T00:00:00Z", "2026-12-07T00:00:01Z", 1),
            app = LabAppMetadata("top.zainzh.rearscreen.compat", "4.0.0", 4, "compatibility", "mrss-compat"),
            device = LabDeviceMetadata("Xiaomi", "Xiaomi", "Model-X", "device-x", "Model-X", 36, "16", "OS1", "OS1", "a".repeat(64)),
            entries = listOf(LabBundleEntry("snapshots/state.txt", "ok".toByteArray(), "snapshot")),
            knownGaps = listOf(LabKnownGap("display", "probe_failed", "Authorization: Bearer private-token"))
        )
        val preview = LabBundlePackager().preview(draft)
        val summary = LabGitHubSummaryHelper.create(draft, preview)

        assertTrue(summary.issueUrl.startsWith("https://github.com/lhly/ReMRSS/issues/new?"))
        assertFalse(summary.issueUrl.contains("private-token"))
        assertFalse(summary.issueUrl.contains(".zip"))
        assertTrue(summary.text.contains("[REDACTED_TOKEN]"))
        assertTrue(summary.issueUrl.contains("%5BREDACTED_TOKEN%5D"))
    }

    private fun writeSampleZip(file: File, model: String) {
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("""{"captureMode":"DEVICE_PROBE","device":{"model":"$model"}}""".toByteArray())
            zip.closeEntry()
        }
    }
}
