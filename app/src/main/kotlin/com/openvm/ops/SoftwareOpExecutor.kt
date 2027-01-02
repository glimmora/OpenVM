package com.openvm.ops

import android.content.Context
import com.openvm.SoftwareOps
import kotlin.coroutines.cancellation.CancellationException

/**
 * Engine binding for the software-manager batches (environment-card kebab
 * "Install software" / "Remove software").
 *
 * The sheet used to run these batches in its own `rememberCoroutineScope` —
 * dismissing the sheet killed the batch mid-install. This executor wraps the
 * legacy [SoftwareOps] batch calls so the engine can run them app-scoped
 * (worker + foreground service notification), surviving sheet dismissal and
 * process switches.
 *
 * Guest package-manager batches are idempotent: re-running an install (or
 * remove) after a cancel or interruption is safe — already-finished packages
 * resolve to quick no-ops, so [OperationEngine.retry] can simply re-execute
 * the same payload.
 */
class SoftwareOpExecutor(context: Context) : OperationExecutor {

    private val appContext = context.applicationContext

    override val supportedKinds: Set<OperationKind> =
        setOf(OperationKind.SOFTWARE_INSTALL, OperationKind.SOFTWARE_REMOVE)

    override suspend fun execute(request: OperationRequest, ctx: OpContext): OperationOutcome {
        if (ctx.isCancelled()) return OperationOutcome(false, -1, "Cancelled.")
        val catalogIds = OpPayloads.softwareCatalogIds(request.payloadJson)
        val extras = OpPayloads.softwareExtraNames(request.payloadJson)
        return try {
            val ops = SoftwareOps(appContext)
            val result = if (request.kind == OperationKind.SOFTWARE_INSTALL) {
                ops.install(request.containerId, catalogIds, extras) { line -> ctx.onLogLine(line) }
            } else {
                ops.remove(request.containerId, catalogIds, extras) { line -> ctx.onLogLine(line) }
            }
            OperationOutcome(result.ok, result.exitCode, result.message)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            OperationOutcome(false, -1, "Guest exec failed: ${t.message}")
        }
    }
}
