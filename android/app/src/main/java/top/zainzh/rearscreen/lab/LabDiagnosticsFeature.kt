package top.zainzh.rearscreen.lab

import android.content.Context

/** Placeholder owned by the compatibility diagnostics feature boundary. */
internal object LabDiagnosticsFeature {
    fun verifyResources(context: Context) {
        val resourceId = context.resources.getIdentifier(
            "lab_disclaimer_title",
            "string",
            context.packageName,
        )
        check(resourceId != 0) { "Compatibility diagnostics resources are missing" }
    }
}
