package top.zainzh.rearscreen.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import java.io.File

class LabRedactorTest {
    @Test fun redactsPrivacyFieldsAndDropsUnrelatedLogcatLines() {
        val input = """I/ReMRSSProbe: android.text="private message" mPrimaryClip="clipboard secret" android_id=1234567890abcdef
I/com.other.shopping.App: user bought medicine
E/DisplayManager: device 490154203237518 mac=02:11:22:33:44:55 ro.serialno=ABC123
Authorization: Bearer abc.def-token
user@example.com"""

        val result = LabRedactor.redact(input)

        assertFalse(result.text.contains("private message"))
        assertFalse(result.text.contains("clipboard secret"))
        assertFalse(result.text.contains("com.other.shopping"))
        assertFalse(result.text.contains("490154203237518"))
        assertFalse(result.text.contains("02:11:22:33:44:55"))
        assertFalse(result.text.contains("ABC123"))
        assertFalse(result.text.contains("abc.def-token"))
        assertFalse(result.text.contains("user@example.com"))
        assertTrue(result.text.contains("[REDACTED_NOTIFICATION]"))
        assertTrue(result.text.contains("[REDACTED_CLIPBOARD]"))
        assertEquals(1, result.countsByRule["third_party_log"])
        assertEquals(1, result.countsByRule["email"])
    }

    @Test fun matchesPythonV1TextAndCountsForSharedFixture() {
        val input = """I/ReMRSSProbe: android.text="private message" mPrimaryClip="clipboard secret" android_id=1234567890abcdef
I/com.other.shopping.App: user bought medicine
12-07 12:00:00.000 1234 1234 top.zainzh.rearscreen I/Service: Display 3 connected
E/DisplayManager: imei=490154203237518 ro.serialno=ABC123 mac=02:11:22:33:44:55
Authorization: Bearer abc.def-token
accountName="person@example.com"
Cookie: session=private-cookie
access_token=secret-value
IMEI=490154203237518 MEID=0123456789ABCD
ro.boot.serialno=SERIAL-ABC android_id=abcdef0123456789 ssa_id=0123456789abcdef
Account {name=alice, type=mail} username=alice
Phone +1 415 555 1320
"""
        val process = ProcessBuilder(
            "python3", "-c",
            "import json,sys; from lab_bundle.redaction import redact_text; text,counts=redact_text(sys.stdin.read()); print(json.dumps({'text':text,'counts':counts}))"
        ).directory(findRepositoryRoot()).apply {
            environment()["PYTHONPATH"] = File(directory(), "tools").absolutePath
        }.start()
        process.outputStream.bufferedWriter().use { it.write(input) }
        val expected = JSONObject(process.inputStream.bufferedReader().readText())
        assertEquals(0, process.waitFor())
        val actual = LabRedactor.redact(input)
        assertEquals(expected.getString("text"), actual.text)
        assertEquals(expected.getJSONObject("counts").toString(), JSONObject(actual.countsByRule).toString())
    }

    @Test fun redactsFailureDiagnosticsWithoutChangingStructuredTimestamps() {
        val timestamp = 1_700_000_000_000L
        val input = """{"timestampMs":$timestamp,"windowStartMs":1699999990000,"durationMs":10000,"phone":13800138000,"imei":123456789012345,"Authorization":"Bearer secret-token","android.text":"private message","ClipData":"clipboard secret","records":[{"message":"caller phone 13800138000"}]}"""

        val redacted = LabRedactor.redact(input).text
        val parsed = JSONObject(redacted)

        assertEquals(timestamp, parsed.getLong("timestampMs"))
        assertEquals(1_699_999_990_000L, parsed.getLong("windowStartMs"))
        assertEquals(10_000L, parsed.getLong("durationMs"))
        assertEquals("[REDACTED_PHONE]", parsed.getString("phone"))
        assertEquals("[REDACTED_DEVICE_ID]", parsed.getString("imei"))
        assertEquals("[REDACTED_NOTIFICATION]", parsed.getString("android.text"))
        assertEquals("[REDACTED_CLIPBOARD]", parsed.getString("ClipData"))
        assertFalse(parsed.has("Authorization"))
    }

    private fun findRepositoryRoot(): File {
        var current: File? = File(System.getProperty("user.dir"))
        while (current != null && !File(current, "tools/lab_bundle/redaction.py").exists()) current = current.parentFile
        return requireNotNull(current)
    }
}
