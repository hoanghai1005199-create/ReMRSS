package top.zainzh.rearscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabBuildPolicyTest {
    @Test
    fun policyMatchesTheVariantCompileTimeFlag() {
        assertEquals(BuildConfig.LAB_DIAGNOSTICS, LabBuildPolicy.isLabDiagnosticsEnabled())
        assertEquals(!BuildConfig.LAB_DIAGNOSTICS, LabBuildPolicy.areReleaseUpdatesAllowed())
    }

    @Test
    fun updateGateRejectsLabBuildsAndAllowsReleaseBuilds() {
        assertFalse(LabBuildPolicy.areReleaseUpdatesAllowed(true))
        assertTrue(LabBuildPolicy.areReleaseUpdatesAllowed(false))
    }
}
