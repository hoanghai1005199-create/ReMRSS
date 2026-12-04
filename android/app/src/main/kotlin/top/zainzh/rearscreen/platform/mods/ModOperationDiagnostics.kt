package top.zainzh.rearscreen.platform.mods

import android.content.Context
import top.zainzh.rearscreen.FailureDiagnostics
import top.zainzh.rearscreen.platform.runtime.IsolatedModRuntimeClient
import java.util.UUID
import java.util.concurrent.CancellationException

/** Host-side Mod operation evidence. No module identity, payload, config, or engine text is retained. */
internal object ModOperationDiagnostics {
    fun newOperationId(): String = UUID.randomUUID().toString()

    fun verifyPackage(context: Context, archive: ByteArray, operationId: String): VerifiedModPackage = try {
        ModPackageReader.read(archive.inputStream())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        record(context, operationId, FailureDiagnostics.Stage.MOD_PACKAGE_VERIFY,
            FailureDiagnostics.Outcome.REJECTED, packageFailure(failure))
        throw failure
    }

    fun record(
        context: Context,
        operationId: String,
        stage: FailureDiagnostics.Stage,
        outcome: FailureDiagnostics.Outcome,
        reason: FailureDiagnostics.Reason = FailureDiagnostics.Reason.UNKNOWN,
    ) {
        FailureDiagnostics.record(context.applicationContext, FailureDiagnostics.Record(
            operationId = operationId,
            timestampMs = System.currentTimeMillis(),
            feature = FailureDiagnostics.Feature.MOD,
            entry = FailureDiagnostics.Entry.MOD_MANAGER,
            stage = stage,
            outcome = outcome,
            reason = reason,
            evidence = emptySet(),
        ))
    }

    fun packageFailure(error: Throwable): FailureDiagnostics.Reason {
        val packageError = generateSequence(error) { it.cause }
            .take(8)
            .filterIsInstance<ModPackageException>()
            .firstOrNull()?.code
        return when (packageError) {
            ModPackageError.INVALID_SIGNATURE, ModPackageError.INVALID_AUTHOR_KEY -> FailureDiagnostics.Reason.MOD_SIGNATURE_INVALID
            else -> FailureDiagnostics.Reason.MOD_PACKAGE_REJECTED
        }
    }

    fun installFailure(error: Throwable, authorChanged: Boolean): FailureDiagnostics.Reason = when {
        authorChanged -> FailureDiagnostics.Reason.MOD_AUTHOR_CHANGED
        else -> packageFailure(error).takeIf { it == FailureDiagnostics.Reason.MOD_SIGNATURE_INVALID }
            ?: FailureDiagnostics.Reason.MOD_PACKAGE_REJECTED
    }

    fun runtimeFailure(error: IsolatedModRuntimeClient.EngineCallError): FailureDiagnostics.Reason = when (error.category()) {
        IsolatedModRuntimeClient.EngineFaultCategory.SCRIPT,
        IsolatedModRuntimeClient.EngineFaultCategory.MIGRATION -> FailureDiagnostics.Reason.MOD_RUNTIME_SCRIPT_ERROR
        IsolatedModRuntimeClient.EngineFaultCategory.BUDGET -> FailureDiagnostics.Reason.MOD_RUNTIME_LIMIT
        IsolatedModRuntimeClient.EngineFaultCategory.OTHER,
        IsolatedModRuntimeClient.EngineFaultCategory.INVALID_RESULT,
        IsolatedModRuntimeClient.EngineFaultCategory.INPUT,
        IsolatedModRuntimeClient.EngineFaultCategory.RUNTIME_STATE -> FailureDiagnostics.Reason.MOD_RUNTIME_FAILURE
    }

    fun runtimeFailure(code: String): FailureDiagnostics.Reason = when (code) {
        "E_WORKER_DIED" -> FailureDiagnostics.Reason.MOD_RUNTIME_DISCONNECTED
        "E_BUSY" -> FailureDiagnostics.Reason.RESOURCE_BUSY
        "E_CPU_BUDGET", "E_EFFECT_CHAIN_CPU_LIMIT", "E_EFFECT_CHAIN_LIMIT" -> FailureDiagnostics.Reason.MOD_RUNTIME_LIMIT
        "E_SCRIPT", "E_MIGRATION" -> FailureDiagnostics.Reason.MOD_RUNTIME_SCRIPT_ERROR
        "E_RUNTIME_RESULT", "E_RUNTIME_STATE", "E_INVALID_STATE" -> FailureDiagnostics.Reason.MOD_RUNTIME_FAILURE
        else -> FailureDiagnostics.Reason.MOD_RUNTIME_FAILURE
    }
}
