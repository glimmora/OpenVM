package com.openvm.ops

import android.content.Context
import com.openvm.DesktopOps
import kotlinx.coroutines.CancellationException

/**
 * Engine executor for the kebab "Desktop" manager: binds the sheet's
 * install / remove batch ([DesktopOps.install] / [DesktopOps.remove]) into
 * the operation engine, so the guest package-manager run survives sheet
 * dismissal, app switches and process death instead of dying with the
 * sheet's coroutine scope.
 *
 * The package-manager batches are idempotent — re-running an install for an
 * already-installed package set is a fast no-op — so an operation that was
 * cancelled or interrupted can safely be re-run from the engine.
 *
 * [DesktopOps.use] is deliberately NOT engine-tracked: switching desktops is
 * an instant config write with immediate in-sheet feedback, not a batch.
 */
class DesktopOpExecutor(context: Context) : OperationExecutor {

    private val appContext = context.applicationContext

    override val supportedKinds: Set<OperationKind> =
        setOf(OperationKind.DESKTOP_INSTALL, OperationKind.DESKTOP_REMOVE)

    override suspend fun execute(request: OperationRequest, ctx: OpContext): OperationOutcome {
        if (ctx.isCancelled()) return OperationOutcome(false, -1, "Cancelled.")
        val desktopId = OpPayloads.desktopId(request.payloadJson)
            ?: return OperationOutcome(false, -1, "Malformed desktop operation payload.")
        return try {
            val result = when (request.kind) {
                OperationKind.DESKTOP_INSTALL ->
                    DesktopOps(appContext).install(request.containerId, desktopId) { line ->
                        ctx.onLogLine(line)
                    }
                OperationKind.DESKTOP_REMOVE ->
                    DesktopOps(appContext).remove(request.containerId, desktopId) { line ->
                        ctx.onLogLine(line)
                    }
                else -> return OperationOutcome(false, -1, "Unsupported desktop operation kind.")
            }
            OperationOutcome(result.ok, result.exitCode, result.message)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            OperationOutcome(false, -1, "Guest exec failed: ${t.message}")
        }
    }
}
