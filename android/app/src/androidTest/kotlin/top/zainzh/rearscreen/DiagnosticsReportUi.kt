package top.zainzh.rearscreen

import android.app.Activity
import android.app.Instrumentation
import android.net.Uri
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/** Drives the existing diagnostics share action and reads its granted FileProvider content. */
class DiagnosticsReportUi(
    private val instrumentation: Instrumentation,
    private val activity: Activity,
) {
    fun openDiagnostics() {
        val diagnostics = NativeStrings.get(activity, "diagnostics")
        val visibleDiagnostics = find(diagnostics, byDescription = false)
        if (visibleDiagnostics != null && hasClickableAncestor(visibleDiagnostics)) {
            click(visibleDiagnostics)
        } else {
            clickDescription(NativeStrings.get(activity, "nav_settings"))
            clickText(diagnostics)
        }
        waitForText(activity.getString(R.string.compat_copy))
    }

    fun shareReport(): JSONObject {
        clickText(activity.getString(R.string.compat_share))
        val file = File(activity.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        waitFor { file.isFile }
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

    private fun clickDescription(value: String) {
        val node = waitForNode(value, byDescription = true)
        click(node)
    }

    private fun clickText(value: String) = click(waitForVisibleText(value))

    private fun click(node: android.view.accessibility.AccessibilityNodeInfo?) {
        var target = checkNotNull(node) { "Expected diagnostics action is not visible" }
        while (!target.isClickable) {
            val parent = target.parent ?: break
            target = parent
        }
        check(target.isClickable && target.performAction(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,
        )) { "Expected diagnostics action must be clickable" }
    }

    private fun waitForText(value: String) = waitForNode(value, byDescription = false)

    private fun waitForNode(value: String, byDescription: Boolean): android.view.accessibility.AccessibilityNodeInfo {
        var found: android.view.accessibility.AccessibilityNodeInfo? = null
        waitFor {
            found = find(value, byDescription)
            found?.let(::hasClickableAncestor) == true
        }
        return checkNotNull(found) { uiSummary() }
    }

    private fun hasClickableAncestor(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        var current: android.view.accessibility.AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) return true
            current = current.parent
        }
        return false
    }

    private fun waitForVisibleText(value: String): android.view.accessibility.AccessibilityNodeInfo {
        var found: android.view.accessibility.AccessibilityNodeInfo? = null
        waitFor {
            found = find(value, byDescription = false)
            if (found == null) {
                instrumentation.uiAutomation.rootInActiveWindow?.let { root ->
                    if (scrollForward(root)) instrumentation.waitForIdleSync()
                }
            }
            found?.let(::hasClickableAncestor) == true
        }
        return checkNotNull(found) { uiSummary() }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(30)
        check(condition()) { "Timed out waiting for diagnostics UI: ${uiSummary()}" }
    }

    private fun find(value: String, byDescription: Boolean): android.view.accessibility.AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return find(root, value, byDescription)
    }

    private fun scrollForward(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        if (node.isScrollable && node.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            )) return true
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            if (scrollForward(child)) return true
        }
        return false
    }

    private fun find(
        node: android.view.accessibility.AccessibilityNodeInfo,
        value: String,
        byDescription: Boolean,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val actual = if (byDescription) node.contentDescription else node.text
        if (actual?.toString() == value) return node
        for (index in 0 until node.childCount) {
            val found = node.getChild(index)?.let { find(it, value, byDescription) }
            if (found != null) return found
        }
        return null
    }

    private fun uiSummary(): String {
        val root = instrumentation.uiAutomation.rootInActiveWindow
        val labels = listOf(
            NativeStrings.get(activity, "nav_settings"),
            NativeStrings.get(activity, "diagnostics"),
            activity.getString(R.string.compat_share),
            activity.getString(R.string.compat_copy),
            activity.getString(R.string.ui_cancel),
            activity.getString(R.string.ui_check_updates),
        )
        val visible = labels.filter { find(it, byDescription = true) != null || find(it, byDescription = false) != null }
        return "activity=${activity.javaClass.name}, hasWindowFocus=${activity.hasWindowFocus()}, " +
            "activeWindow=${root?.packageName}/${root?.className}, visibleKnownControls=$visible"
    }
}
