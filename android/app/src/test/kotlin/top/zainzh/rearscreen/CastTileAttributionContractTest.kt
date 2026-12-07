package top.zainzh.rearscreen

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class CastTileAttributionContractTest {
    @Test fun onlyThePrivateTileTrampolineCanMarkAUriCastAsTileOrigin() {
        val manifest = xml("android/app/src/main/AndroidManifest.xml")
        val activities = manifest.getElementsByTagName("activity").let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }
        val privateTile = activities.single { it.getAttribute("android:name") == ".CastTileUriActivity" }
        assertEquals("false", privateTile.getAttribute("android:exported"))
        assertFalse((0 until privateTile.childNodes.length).any {
            privateTile.childNodes.item(it).nodeName == "intent-filter"
        })
        val service = manifest.getElementsByTagName("service").let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }.single { it.getAttribute("android:name") == ".UriCommandService" }
        assertEquals("false", service.getAttribute("android:exported"))

        val tile = source("android/app/src/main/java/top/zainzh/rearscreen/SwitchToRearTileService.java")
        assertTrue(tile.contains("new Intent(this, CastTileUriActivity.class)"))
        assertTrue(tile.contains("PendingIntent.FLAG_IMMUTABLE"))
        val receiver = source("android/app/src/main/java/top/zainzh/rearscreen/UriReceiverActivity.java")
        assertTrue(receiver.contains("protected boolean isTrustedCastTileRoute() { return false; }"))
        assertTrue(receiver.contains("if (isTrustedCastTileRoute() && (\"switch\".equals(uri.getHost())"))
        assertFalse(receiver.contains("putExtra(UriCommandService.EXTRA_CAST_TILE, intent.getBooleanExtra(\"fromQuickSettings\""))
        assertTrue(source("android/app/src/main/java/top/zainzh/rearscreen/CastTileUriActivity.java")
            .contains("extends UriReceiverActivity"))
    }

    private fun xml(path: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file(path))
    private fun source(path: String) = file(path).readText()
    private fun file(path: String): File {
        var cursor = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(8) {
            val candidate = File(cursor, path)
            if (candidate.isFile) return candidate
            cursor = cursor.parentFile ?: return@repeat
        }
        error("Missing source fixture: $path")
    }
}
