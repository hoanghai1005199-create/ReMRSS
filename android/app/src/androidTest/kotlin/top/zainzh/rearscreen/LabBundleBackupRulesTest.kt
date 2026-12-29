package top.zainzh.rearscreen

import android.accessibilityservice.AccessibilityService
import android.app.UiAutomation
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.nio.file.Files
import top.zainzh.rearscreen.lab.AndroidLabShareDispatcher
import top.zainzh.rearscreen.lab.LabBundleRepository
import top.zainzh.rearscreen.lab.LabShareRequest

class LabBundleBackupRulesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun legacyLabBundleFolderIsExcludedFromCloudAndDeviceBackups() {
        assertEquals(setOf("file:lab_bundles/"), backupExclusions(R.xml.lab_bundle_backup_rules, "full-backup-content"))
        assertEquals(
            setOf("cloud-backup:file:lab_bundles/", "device-transfer:file:lab_bundles/"),
            backupExclusions(R.xml.lab_bundle_data_extraction_rules, "data-extraction-rules"),
        )
    }

    @Test fun existingLocalBundleStillResolvesThroughTheLabFileProvider() {
        assumeTrue("The local lab bundle provider is only enabled for lab builds", BuildConfig.LAB_DIAGNOSTICS)
        val directory = File(context.filesDir, "lab_bundles").apply { mkdirs() }
        val bundle = File.createTempFile("provider-test-", ".zip", directory)
        val expected = byteArrayOf(1, 3, 5, 7)
        try {
            bundle.writeBytes(expected)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.labbundles", bundle)
            val shared = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
            assertTrue(uri.toString().startsWith("content://${context.packageName}.labbundles/"))
            assertTrue(expected.contentEquals(shared))
        } finally {
            bundle.delete()
            if (directory.listFiles()?.isEmpty() == true) directory.delete()
        }
    }

    @Test fun cancelledSystemShareLeavesOnlyTestBundleAvailableAndDeletable() {
        assumeTrue("The local lab bundle provider is only enabled for lab builds", BuildConfig.LAB_DIAGNOSTICS)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.uiAutomation
        val rootDirectory = File(context.filesDir, "lab_bundles").apply { mkdirs() }
        val testDirectory = Files.createTempDirectory(rootDirectory.toPath(), "share-cancel-").toFile()
        val bundle = File(testDirectory, "cancelled-share.zip")
        val contents = byteArrayOf(3, 1, 4, 1, 5, 9)
        val repository = LabBundleRepository(testDirectory)
        try {
            bundle.writeBytes(contents)
            AndroidLabShareDispatcher(context).dispatch(LabShareRequest(bundle))

            val chooserPackage = awaitShareChooser(uiAutomation)
            assertTrue("Expected the Android share chooser, got $chooserPackage", chooserPackage != null)
            assertTrue(
                "Back should dismiss the visible Android share chooser",
                uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK),
            )

            assertTrue("Canceling Share must leave the local bundle in place", bundle.isFile)
            val recent = repository.listRecent()
            assertEquals(listOf(bundle.name), recent.map { it.fileName })
            assertTrue(contents.contentEquals(bundle.readBytes()))
            assertTrue("The retained test bundle should remain deletable", repository.delete(bundle.name))
            assertFalse(bundle.exists())
        } finally {
            bundle.delete()
            if (testDirectory.listFiles()?.isEmpty() == true) testDirectory.delete()
        }
    }

    private fun awaitShareChooser(uiAutomation: UiAutomation): String? {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val packageName = uiAutomation.rootInActiveWindow?.packageName?.toString()
            if (packageName == "com.android.intentresolver" || packageName == "android") {
                return packageName
            }
            SystemClock.sleep(100L)
        }
        return null
    }

    private fun backupExclusions(resourceId: Int, rootTag: String): Set<String> {
        val parser = context.resources.getXml(resourceId)
        val exclusions = linkedSetOf<String>()
        var group = ""
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "cloud-backup", "device-transfer" -> group = parser.name
                        "exclude" -> {
                            val domain = parser.getAttributeValue(null, "domain")
                            val path = parser.getAttributeValue(null, "path")
                            exclusions += if (group.isEmpty()) "$domain:$path" else "$group:$domain:$path"
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && parser.name == rootTag) {
                    break
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }
        return exclusions
    }
}
