package top.zainzh.rearscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastFailureDiagnosticsTest {
    @Test
    fun directNotificationReturnKeepsConfirmedTaskEvidenceThroughFinalClassification() {
        val completed = CastFailureDiagnostics.classifyDirectNotificationReturn(
            taskReturnConfirmed = true,
            launcherRestoreAttempted = true,
            launcherRestored = true,
        )
        assertEquals(FailureDiagnostics.Outcome.COMPLETED, completed.outcome)
        assertTrue(FailureDiagnostics.Evidence.TASK_RETURN_CONFIRMED in completed.evidence)
        assertTrue(FailureDiagnostics.Evidence.LAUNCHER_RESTORE_CONFIRMED in completed.evidence)

        val taskOnly = CastFailureDiagnostics.classifyDirectNotificationReturn(
            taskReturnConfirmed = true,
            launcherRestoreAttempted = false,
            launcherRestored = false,
        )
        assertEquals(FailureDiagnostics.Outcome.PARTIAL, taskOnly.outcome)
        assertTrue(FailureDiagnostics.Evidence.TASK_RETURN_CONFIRMED in taskOnly.evidence)
        assertFalse(FailureDiagnostics.Evidence.LAUNCHER_RESTORE_CONFIRMED in taskOnly.evidence)

        val attemptedOnly = CastFailureDiagnostics.classifyDirectNotificationReturn(
            taskReturnConfirmed = false,
            launcherRestoreAttempted = false,
            launcherRestored = false,
        )
        assertEquals(FailureDiagnostics.Outcome.UNCONFIRMED, attemptedOnly.outcome)
        assertTrue(attemptedOnly.evidence.isEmpty())
    }
}
