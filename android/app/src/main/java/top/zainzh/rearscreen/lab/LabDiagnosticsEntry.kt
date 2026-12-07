package top.zainzh.rearscreen.lab

import android.content.Context

/** Compile-time isolated entry to the compatibility-build diagnostics package. */
object LabDiagnosticsEntry {
    @JvmStatic
    fun initialize(context: Context) {
        LabDiagnosticsFeature.verifyResources(context)
    }
}
