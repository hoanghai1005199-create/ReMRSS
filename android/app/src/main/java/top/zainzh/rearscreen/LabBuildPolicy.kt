package top.zainzh.rearscreen

/** Build-time policy shared by update entry points. */
object LabBuildPolicy {
    @JvmStatic
    fun isLabDiagnosticsEnabled(): Boolean = BuildConfig.LAB_DIAGNOSTICS

    @JvmStatic
    fun areReleaseUpdatesAllowed(): Boolean = areReleaseUpdatesAllowed(BuildConfig.LAB_DIAGNOSTICS)

    @JvmStatic
    fun areReleaseUpdatesAllowed(labDiagnosticsEnabled: Boolean): Boolean = !labDiagnosticsEnabled
}
