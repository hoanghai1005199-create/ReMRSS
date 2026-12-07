package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.json.JSONObject
import java.nio.file.Files
import java.time.Instant

class LabBundlePackagerTest {
    @Test fun rejectsInvalidUtf8ForTextClassifiedEntries() {
        listOf(
            LabBundleEntry("snapshots/state.txt", byteArrayOf(0xC3.toByte(), 0x28), "snapshot"),
            LabBundleEntry("logs/session.txt", byteArrayOf(0xC3.toByte(), 0x28), "log"),
            LabBundleEntry("diagnostics/failure.txt", byteArrayOf(0xC3.toByte(), 0x28), "diagnostics"),
        ).forEach { entry ->
            assertThrows(IllegalArgumentException::class.java) {
                LabBundlePackager().preview(draft(entry))
            }
        }
    }

    @Test fun rejectsInvalidUtf8ForJsonPathsEvenOutsideTextCategories() {
        val entry = LabBundleEntry("attachments/metadata.json", byteArrayOf(0xC3.toByte(), 0x28), "attachment")
        assertThrows(IllegalArgumentException::class.java) {
            LabBundlePackager().preview(draft(entry))
        }
    }

    @Test fun rejectsMalformedJsonAfterRedaction() {
        val draft = draft(
            LabBundleEntry("diagnostics/failure.json", "not json".toByteArray(), "diagnostics")
        )
        val output = Files.createTempFile("lab-invalid-json", ".zip").toFile()

        try {
            assertThrows(IllegalArgumentException::class.java) {
                LabBundlePackager().writeZip(draft, setOf("diagnostics/failure.json"), output)
            }
        } finally {
            output.delete()
        }
    }

    @Test fun redactedJsonEntryRemainsParseable() {
        val input = """{"timestampMs":1700000000000,"message":"email user@example.com"}"""
        val draft = draft(LabBundleEntry("diagnostics/failure.json", input.toByteArray(), "diagnostics"))
        val output = Files.createTempFile("lab-valid-json", ".zip").toFile()

        try {
            LabBundlePackager().writeZip(draft, setOf("diagnostics/failure.json"), output)
            java.util.zip.ZipFile(output).use { zip ->
                val redacted = zip.getInputStream(zip.getEntry("diagnostics/failure.json"))
                    .bufferedReader().use { it.readText() }
                assertEquals(1_700_000_000_000L, JSONObject(redacted).getLong("timestampMs"))
            }
        } finally {
            output.delete()
        }
    }

    @Test fun rootNumberJsonKeepsLongTimestampNumeric() {
        val draft = draft(LabBundleEntry("snapshots/timestamp.json", "1700000000000".toByteArray(), "snapshot"))
        val output = Files.createTempFile("lab-json-number", ".zip").toFile()

        try {
            LabBundlePackager().writeZip(draft, setOf("snapshots/timestamp.json"), output)
            java.util.zip.ZipFile(output).use { zip ->
                val timestamp = zip.getInputStream(zip.getEntry("snapshots/timestamp.json"))
                    .bufferedReader().use { it.readText() }
                assertEquals(1_700_000_000_000L,
                    (org.json.JSONTokener(timestamp).nextValue() as Number).toLong())
            }
        } finally {
            output.delete()
        }
    }

    @Test fun JSONTruncationStopsWhenAValidDocumentCannotFit() {
        assertNull(LabJsonTruncation.truncate("""{"message":"small"}""", 8))
    }

    @Test fun finalZipRespectsHardLimitAndUsesCurrentReleaseIsolationState() {
        val highEntropy = buildString {
            var value = 0x12345678
            repeat(24_000) {
                value = value * 1103515245 + 12345
                append(('a'.code + ((value ushr 16) and 25)).toChar())
            }
        }
        val draft = draft(
            LabBundleEntry("snapshots/state.json", """{"state":"$highEntropy"}""".toByteArray(), "snapshot")
        ).copy(
            entries = listOf(
                LabBundleEntry("snapshots/state.json", """{"state":"$highEntropy"}""".toByteArray(), "snapshot"),
                LabBundleEntry("attachments/optional.png", ByteArray(32_000) { (it * 31).toByte() }, "attachment", optional = true, selected = true, textPreview = null)
            ),
            sizeLimitBytes = 4096
        )
        val isolation = LabReleaseIsolationState(installed = true, isolated = true, mode = "PM_DISABLE_USER")
        val output = Files.createTempFile("lab-hard-limit", ".zip").toFile()

        try {
            LabBundlePackager().writeZip(
                draft,
                draft.entries.map { it.path }.toSet(),
                output,
                releaseIsolationOverride = isolation
            )

            assertEquals(true, output.length() <= draft.sizeLimitBytes)
            java.util.zip.ZipFile(output).use { zip ->
                assertEquals(null, zip.getEntry("attachments/optional.png"))
                val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() })
                assertEquals(true, manifest.getJSONObject("releaseIsolation").getBoolean("isolated"))
                assertEquals(true, manifest.getJSONObject("truncation").getBoolean("truncated"))
                assertEquals(1, manifest.getJSONObject("truncation").getJSONArray("droppedItems").length())
                assertEquals("attachments/optional.png",
                    manifest.getJSONObject("truncation").getJSONArray("droppedItems").getString(0))
                assertTrue(manifest.getJSONArray("knownGaps").length() > 0)
                JSONObject(zip.getInputStream(zip.getEntry("snapshots/state.json")).bufferedReader().use { it.readText() })
            }
        } finally {
            output.delete()
        }
    }

    @Test fun finalZipCanBoundLargeUtf8TextSnapshot() {
        val text = buildString {
            repeat(24_000) { append("后屏诊断行 $it: unexpected display state\n") }
        }
        val draft = draft(LabBundleEntry("snapshots/dumpsys_display.txt", text.toByteArray(), "snapshot"))
            .copy(sizeLimitBytes = 4096)
        val output = Files.createTempFile("lab-text-snapshot-limit", ".zip").toFile()

        try {
            LabBundlePackager().writeZip(draft, setOf("snapshots/dumpsys_display.txt"), output)
            assertTrue(output.length() <= draft.sizeLimitBytes)
            java.util.zip.ZipFile(output).use { zip ->
                val snapshot = zip.getInputStream(zip.getEntry("snapshots/dumpsys_display.txt"))
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                assertTrue(snapshot.endsWith("\n[truncated]\n"))
                val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() })
                assertTrue(manifest.getJSONObject("truncation").getBoolean("truncated"))
                assertEquals(0, manifest.getJSONObject("truncation").getJSONArray("droppedItems").length())
            }
        } finally {
            output.delete()
        }
    }

    private fun draft(entry: LabBundleEntry) = LabBundleDraft(
        captureMode = "TEST",
        timeWindow = LabTimeWindow(Instant.EPOCH.toString(), Instant.EPOCH.toString(), 0),
        app = LabAppMetadata("pkg", "1", 1, "test", "test"),
        device = LabDeviceMetadata("maker", "brand", "model", "device", "market", 1, "release", "miui", "build", "hash"),
        entries = listOf(entry)
    )
}
