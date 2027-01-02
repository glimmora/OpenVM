package com.openvm.ops

import android.content.Context
import android.util.Log
import com.openvm.ContainerManager
import com.openvm.ProotRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Android-facing facade of the background operation engine.
 *
 * Large guest batches (software install/remove, desktop install/remove) are
 * enqueued here instead of run inside a sheet's coroutine scope, so they keep
 * running when the sheet is dismissed or the app is switched away — the
 * [OperationForegroundService] mirrors them into notifications, and the
 * persisted store lets the next boot resume whatever was interrupted.
 *
 * Wiring (see [com.openvm.OpenVMApp]):
 *  1. [init] — construct the engine with the on-disk store (no workers yet);
 *  2. [attachExecutor] via [OperationExecutors] — bind the guest runners;
 *  3. [resumeInterrupted] — re-queue persisted QUEUED/RUNNING operations.
 *
 * UI surfaces collect [operations] (live, newest first) and call
 * [enqueue]/[cancel]/[retry]/[dismiss] — all safe from the main thread.
 */
object OperationEngine {

    private const val TAG = "OperationEngine"
    private const val OPS_DIR = "openvm-ops"

    private val state = MutableStateFlow<List<TrackedOperation>>(emptyList())

    /**
     * Live snapshot of every tracked operation, newest first. Non-null at
     * class load (empty until [init]) so composables can collect it freely.
     */
    val operations: StateFlow<List<TrackedOperation>> get() = state

    @Volatile
    private var core: OperationEngineCore? = null

    private val initLock = Any()
    private val pendingExecutors = mutableListOf<OperationExecutor>()

    /**
     * Construct the engine against `filesDir/openvm-ops` and load persisted
     * operations into the live list. Idempotent; call once from
     * Application.onCreate. Does NOT start workers — call
     * [resumeInterrupted] once the executors are attached.
     */
    fun init(context: Context) {
        if (core != null) return
        synchronized(initLock) {
            if (core != null) return
            val appContext = context.applicationContext
            val engine = OperationEngineCore(
                store = OperationStore(File(appContext.filesDir, OPS_DIR)),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                rootfsPathResolver = { containerId ->
                    try {
                        val manager = ContainerManager(appContext)
                        if (manager.getContainer(containerId) == null) {
                            null
                        } else {
                            manager.getContainerRootfsPath(containerId)
                        }
                    } catch (_: Throwable) {
                        null
                    }
                }
            )
            pendingExecutors.forEach { engine.attachExecutor(it) }
            pendingExecutors.clear()
            engine.loadPersisted()
            core = engine
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                engine.operations.collect { state.value = it }
            }
        }
    }

    /**
     * Boot-time resume: re-queue every operation persisted in QUEUED/RUNNING
     * (guest batches are idempotent) and start their workers. Call after the
     * executors are attached.
     */
    fun resumeInterrupted() {
        core?.resumeStaleOnLoad()
    }

    /** Register (or replace) the executor serving [OperationExecutor.supportedKinds]. */
    fun attachExecutor(executor: OperationExecutor) {
        synchronized(initLock) {
            val engine = core
            if (engine == null) {
                pendingExecutors.add(executor)
            } else {
                engine.attachExecutor(executor)
            }
        }
    }

    /**
     * Queue a request. Returns the new operation id — or the id of the
     * already-active operation with the same kind + container (a second tap
     * never double-runs the same batch). Returns "" if called before [init]
     * (the app always inits first; this is a defensive path).
     */
    fun enqueue(request: OperationRequest): String {
        val engine = core ?: run {
            Log.w(TAG, "enqueue before init — request dropped")
            return ""
        }
        return engine.enqueue(request)
    }

    /**
     * Cancel an operation: QUEUED ops flip to CANCELLED instantly; RUNNING
     * ops are marked cancel-requested and their guest process is killed —
     * the dying batch resolves through the executor onto CANCELLED.
     */
    fun cancel(id: String) {
        val engine = core ?: return
        val killPath = engine.cancel(id)
        if (killPath != null) {
            try {
                ProotRunner.destroyActiveProcessForRootfs(killPath)
            } catch (_: Throwable) {
                // Best-effort kill; the worker still resolves the outcome.
            }
        }
    }

    /** Re-queue a resumable operation (FAILED / CANCELLED / INTERRUPTED). */
    fun retry(id: String) {
        core?.retry(id)
    }

    /** Remove a finished operation from list + store (active ops refuse). */
    fun dismiss(id: String) {
        core?.dismiss(id)
    }

    /** Remove every finished operation. */
    fun clearFinished() {
        core?.clearFinished()
    }

    fun operationsFor(containerId: String): List<TrackedOperation> =
        core?.operationsFor(containerId) ?: emptyList()

    /** The QUEUED/RUNNING operation for [containerId], or null. */
    fun activeOperationFor(containerId: String): TrackedOperation? =
        core?.activeOperationFor(containerId)

    /** Live in-memory log tail for an operation (empty when unknown). */
    fun logLines(id: String): List<String> =
        core?.logLines(id) ?: emptyList()
}
