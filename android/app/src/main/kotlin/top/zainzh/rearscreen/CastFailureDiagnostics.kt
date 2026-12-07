package top.zainzh.rearscreen

import android.content.Context
import java.util.UUID

/** Keeps one bounded record per observed cast/return operation; identifiers never leave the ledger. */
internal object CastFailureDiagnostics {
    @JvmStatic fun newOperationId(): String = UUID.randomUUID().toString()

    data class DirectNotificationReturnResult(
        val outcome: FailureDiagnostics.Outcome,
        val reason: FailureDiagnostics.Reason,
        val evidence: Set<FailureDiagnostics.Evidence>,
    )

    @JvmStatic
    fun classifyDirectNotificationReturn(
        taskReturnConfirmed: Boolean,
        launcherRestoreAttempted: Boolean,
        launcherRestored: Boolean,
    ): DirectNotificationReturnResult {
        val evidence = buildSet {
            if (taskReturnConfirmed) add(FailureDiagnostics.Evidence.TASK_RETURN_CONFIRMED)
            if (launcherRestored) add(FailureDiagnostics.Evidence.LAUNCHER_RESTORE_CONFIRMED)
        }
        return when {
            taskReturnConfirmed && launcherRestored -> DirectNotificationReturnResult(
                FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN, evidence)
            taskReturnConfirmed || launcherRestored -> DirectNotificationReturnResult(
                FailureDiagnostics.Outcome.PARTIAL,
                if (launcherRestoreAttempted && !launcherRestored) FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE
                else FailureDiagnostics.Reason.UNKNOWN,
                evidence)
            launcherRestoreAttempted && !launcherRestored -> DirectNotificationReturnResult(
                FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE, evidence)
            else -> DirectNotificationReturnResult(
                FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.UNKNOWN, evidence)
        }
    }

    @JvmStatic
    fun recordPhysicalRequest(
        context: Context,
        operationId: String,
        entry: FailureDiagnostics.Entry,
        selectedMode: FailureDiagnostics.CastMode,
        result: PhysicalCastRequestFlow.Result,
        moveGateReason: FailureDiagnostics.Reason? = null,
    ) {
        val outcome = when {
            result.committed && result.keeperStarted -> FailureDiagnostics.Outcome.COMPLETED
            result.committed -> FailureDiagnostics.Outcome.PARTIAL
            result.indeterminate -> FailureDiagnostics.Outcome.UNCONFIRMED
            moveGateReason == FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN -> FailureDiagnostics.Outcome.UNCONFIRMED
            !result.committed && moveGateReason == FailureDiagnostics.Reason.RESOURCE_BUSY -> FailureDiagnostics.Outcome.REJECTED
            else -> FailureDiagnostics.Outcome.FAILED
        }
        val reason = when {
            result.committed && !result.keeperStarted -> FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE
            result.committed || (result.indeterminate && moveGateReason != FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN) ->
                FailureDiagnostics.Reason.UNKNOWN
            moveGateReason != null -> moveGateReason
            !result.committed -> FailureDiagnostics.Reason.CAPABILITY_UNAVAILABLE
            else -> FailureDiagnostics.Reason.UNKNOWN
        }
        record(context, operationId, entry,
            when {
                result.committed || result.indeterminate -> FailureDiagnostics.Stage.HANDOFF
                moveGateReason != null -> FailureDiagnostics.Stage.PREPARE
                else -> FailureDiagnostics.Stage.START
            },
            outcome, reason, selectedMode, FailureDiagnostics.CastMode.DIRECT)
    }

    @JvmStatic
    fun recordOccupancyGate(
        context: Context,
        operationId: String,
        entry: FailureDiagnostics.Entry,
        selectedMode: FailureDiagnostics.CastMode?,
        actualMode: FailureDiagnostics.CastMode,
        occupancy: RearDisplayCastOccupancy.Result,
    ) {
        val confirmedOccupied = occupancy.foreground != null
        record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
            if (confirmedOccupied) FailureDiagnostics.Outcome.REJECTED else FailureDiagnostics.Outcome.UNCONFIRMED,
            if (confirmedOccupied) FailureDiagnostics.Reason.RESOURCE_BUSY else FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN,
            selectedMode, actualMode)
    }

    @JvmStatic
    fun recordOccupancyUnavailable(
        context: Context,
        operationId: String,
        entry: FailureDiagnostics.Entry,
        selectedMode: FailureDiagnostics.CastMode?,
        actualMode: FailureDiagnostics.CastMode,
    ) {
        record(context, operationId, entry, FailureDiagnostics.Stage.PREPARE,
            FailureDiagnostics.Outcome.UNCONFIRMED, FailureDiagnostics.Reason.OCCUPANCY_UNKNOWN,
            selectedMode, actualMode)
    }

    @JvmStatic
    @JvmOverloads
    fun record(
        context: Context,
        operationId: String,
        entry: FailureDiagnostics.Entry,
        stage: FailureDiagnostics.Stage,
        outcome: FailureDiagnostics.Outcome,
        reason: FailureDiagnostics.Reason = FailureDiagnostics.Reason.UNKNOWN,
        selectedMode: FailureDiagnostics.CastMode? = null,
        actualMode: FailureDiagnostics.CastMode? = null,
        evidence: Set<FailureDiagnostics.Evidence> = emptySet(),
    ) {
        FailureDiagnostics.record(context, FailureDiagnostics.Record(
            operationId = operationId,
            timestampMs = System.currentTimeMillis(),
            feature = FailureDiagnostics.Feature.CAST,
            entry = entry,
            stage = stage,
            outcome = outcome,
            reason = reason,
            evidence = evidence,
            selectedCastMode = selectedMode,
            actualCastMode = actualMode,
        ))
    }
}
