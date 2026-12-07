package top.zainzh.rearscreen

import android.app.Activity
import android.content.ClipboardManager
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import java.io.File

/** Uses Compose semantics to drive the existing diagnostics share UI and reads its FileProvider grant. */
class DiagnosticsReportUi(
    private val compose: ComposeTestRule,
    private val activity: Activity,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun openDiagnostics() {
        val diagnostics = NativeStrings.get(activity, "diagnostics")
        compose.onNodeWithContentDescription(NativeStrings.get(activity, "nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(diagnostics))
        compose.onNodeWithText(diagnostics).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(activity.getString(R.string.compat_copy))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    fun shareReport(): JSONObject {
        val file = File(activity.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        file.delete()
        compose.onNodeWithText(activity.getString(R.string.compat_share)).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { file.isFile }

        val uri: Uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", file)
        val report = activity.contentResolver.openInputStream(uri).use { input ->
            checkNotNull(input) { "The diagnostics FileProvider URI must be readable" }
            JSONObject(input.bufferedReader().use { it.readText() })
        }
        instrumentation.uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
        )
        return report
    }

    fun openAndShareReport(): JSONObject {
        openDiagnostics()
        return shareReport()
    }

    fun copyReport(): JSONObject {
        compose.onNodeWithText(activity.getString(R.string.compat_copy)).assertIsDisplayed().performClick()
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        val text = checkNotNull(clipboard.primaryClip?.getItemAt(0)?.text) {
            "The existing diagnostics copy action must populate the clipboard"
        }.toString()
        return JSONObject(text)
    }
}
