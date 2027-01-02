package com.openvm.ops

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.ArrayDeque

/**
 * Pure-JVM engine core: queue, per-container workers, heartbeat, cancel,
 * retry and resume for tracked operations. The Android-facing facade is
 * [OperationEngine]; this class holds all the logic so it can be unit-tested
 * with a temp-dir store and fake executors (no Android framework needed).
 *
 * Concurrency model:
 *  - one worker coroutine per container — batches on the same environment
 *    never overlap (dpkg locks stay safe);
 *  - a global [RUN_SLOTS] semaphore caps concurrent guest runs app-wide;
 *  - every state transition happens under [lock]; guest execution happens
 *    outside it.
 *
 * Persistence: every phase change is written to the [OperationStore]
 * immediately; RUNNING ops additionally persist a heartbeat every
 * [HEARTBEAT_MS]. On the next boot the facade re-queues everything found in
 * QUEUED/RUNNING (package-manager batches are idempotent, so re-running is
 * safe and quick for everything that already finished).
 */
internal class OperationEngineCore(
    private val store: OperationStore,
    private val scope: CoroutineScope,
    private val rootfsPathResolver: (String) -> String?,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /** Live snapshot, newest first. Mirrored to the facade's StateFlow. */
    val operations = MutableStateFlow<List<TrackedOperation>>(emptyList())

    private val lock = Any()
    private val opsById = HashMap<String, TrackedOperation>()
    private val workers = HashMap<String, Job>()
    private val executors = HashMap<OperationKind, OperationExecutor>()
    private val cancelRequested = HashSet<String>()
    private val logBuffers = HashMap<String, ArrayDeque<String>>()
    private val lastPersistMs = HashMap<String, Long>()
    private val runSlots = Semaphore(RUN_SLOTS)

    /** Register (or replace) the executor serving [OperationExecutor.supportedKinds]. */
    fun attachExecutor(executor: OperationExecutor) {
        synchronized(lock) {
            executor.supportedKinds.forEach { executors[it] = executor }
        }
    }

    /** Load persisted operations into the live list (no workers started). */
    fun loadPersisted() {
        synchronized(lock) {
            store.loadAll().forEach { opsById[it.id] = it }
            publishLocked()
        }
    }

    /**
     * Boot-time resume: every operation persisted in QUEUED or RUNNING is
     * re-queued (RUNNING bumps [TrackedOperation.attempt] and notes the
     * resume), then workers are started for the affected containers.
     */
    fun resumeStaleOnLoad() {
        val containers = mutableListOf<String>()
        synchronized(lock) {
            opsById.values
                .filter { it.phase == OperationPhase.QUEUED || it.phase == OperationPhase.RUNNING }
                .forEach { op ->
                    val resumed = if (op.phase == OperationPhase.RUNNING) {
                        op.copy(
                            phase = OperationPhase.QUEUED,
                            attempt = op.attempt + 1,
                            detail = "Resuming after restart"
                        )
                    } else {
                        op
                    }
                    opsById[op.id] = resumed
                    store.save(resumed)
                    containers.add(resumed.request.containerId)
                }
            publishLocked()
        }
        containers.distinct().forEach { ensureWorker(it) }
    }

    /**
     * Queue [request]. Returns the new operation id — or the id of the
     * already-active operation with the same kind + container (a second tap
     * never double-runs the same batch).
     */
    fun enqueue(request: OperationRequest): String {
        val id = synchronized(lock) {
            val existing = opsById.values.firstOrNull {
                it.active &&
                    it.request.kind == request.kind &&
                    it.request.containerId == request.containerId
            }
            if (existing != null) {
                existing.id
            } else {
                val op = TrackedOperation(id = newOperationId(), request = request)
                opsById[op.id] = op
                store.save(op)
                publishLocked()
                op.id
            }
        }
        ensureWorker(request.containerId)
        return id
    }

    /**
     * Cancel [id]. QUEUED ops flip to CANCELLED immediately; RUNNING ops are
     * marked cancel-requested and the caller is told which rootfs guest
     * process to kill (the facade turns that into
     * [com.openvm.ProotRunner.destroyActiveProcessForRootfs]); the dying
     * batch then resolves through the executor and lands on CANCELLED.
     *
     * @return the rootfs path whose guest process should be killed, or null
     *   when nothing needs killing.
     */
    fun cancel(id: String): String? {
        var killPath: String? = null
        synchronized(lock) {
            val op = opsById[id] ?: return null
            when (op.phase) {
                OperationPhase.QUEUED -> {
                    val cancelled = op.copy(
                        phase = OperationPhase.CANCELLED,
                        message = "Cancelled.",
                        updatedAtMs = clock()
                    )
                    opsById[id] = cancelled
                    store.save(cancelled)
                    publishLocked()
                }
                OperationPhase.RUNNING -> {
                    cancelRequested.add(id)
                    killPath = rootfsPathResolver(op.request.containerId)
                }
                else -> {
                    // Terminal already — nothing to do.
                }
            }
        }
        return killPath
    }

    /**
     * Re-queue a resumable operation (FAILED / CANCELLED / INTERRUPTED).
     * The same payload runs again — guest package-manager batches are
     * idempotent, so finished packages resolve to quick no-ops.
     */
    fun retry(id: String) {
        var containerId: String? = null
        synchronized(lock) {
            val op = opsById[id] ?: return
            if (!op.resumable) return
            val retried = op.copy(
                phase = OperationPhase.QUEUED,
                progress = -1f,
                detail = "",
                message = "",
                exitCode = null,
                attempt = op.attempt + 1,
                logTail = emptyList(),
                updatedAtMs = clock()
            )
            opsById[id] = retried
            logBuffers.remove(id)
            lastPersistMs.remove(id)
            store.save(retried)
            publishLocked()
            containerId = retried.request.containerId
        }
        containerId?.let { ensureWorker(it) }
    }

    /** Remove a finished operation from list + store (active ops refuse). */
    fun dismiss(id: String) {
        synchronized(lock) {
            val op = opsById[id] ?: return
            if (op.active) return
            opsById.remove(id)
            logBuffers.remove(id)
            lastPersistMs.remove(id)
            store.delete(id)
            publishLocked()
        }
    }

    /** Remove every finished operation. */
    fun clearFinished() {
        synchronized(lock) {
            opsById.values.filter { it.finished }.forEach { op ->
                opsById.remove(op.id)
                logBuffers.remove(op.id)
                lastPersistMs.remove(op.id)
                store.delete(op.id)
            }
            publishLocked()
        }
    }

    fun operationsFor(containerId: String): List<TrackedOperation> =
        operations.value.filter { it.request.containerId == containerId }

    fun activeOperationFor(containerId: String): TrackedOperation? =
        operations.value.firstOrNull { it.request.containerId == containerId && it.active }

    /** In-memory log tail for an operation (empty when unknown). */
    fun logLines(id: String): List<String> = synchronized(lock) {
        logBuffers[id]?.toList() ?: emptyList()
    }

    // ── workers ──────────────────────────────────────────────────────────────

    private fun ensureWorker(containerId: String) {
        synchronized(lock) {
            val queued = opsById.values.any {
                it.request.containerId == containerId && it.phase == OperationPhase.QUEUED
            }
            if (!queued) return
            val existing = workers[containerId]
            if (existing != null && existing.isActive) return
            workers[containerId] = scope.launch { runWorker(containerId) }
        }
    }

    private suspend fun runWorker(containerId: String) {
        val self = currentJob()
        while (true) {
            while (true) {
                val opId = synchronized(lock) {
                    opsById.values
                        .filter {
                            it.request.containerId == containerId &&
                                it.phase == OperationPhase.QUEUED
                        }
                        .minByOrNull { it.createdAtMs }?.id
                } ?: break
                runSlots.withPermit { runOne(opId) }
            }
            // Exit-race guard: an enqueue/retry that landed between the last
            // null lookup and this check must not strand a QUEUED op with a
            // dying worker — loop again, or deregister atomically.
            val relaunch = synchronized(lock) {
                val queued = opsById.values.any {
                    it.request.containerId == containerId &&
                        it.phase == OperationPhase.QUEUED
                }
                if (queued) {
                    true
                } else {
                    if (workers[containerId] === self) workers.remove(containerId)
                    false
                }
            }
            if (!relaunch) return
        }
    }

    /** Flip a QUEUED op to RUNNING; null when it vanished, was cancelled or cannot run. */
    private fun startOp(opId: String): Pair<OperationExecutor, OperationRequest>? {
        synchronized(lock) {
            val op = opsById[opId] ?: return null
            if (op.phase != OperationPhase.QUEUED) return null
            val started = op.copy(
                phase = OperationPhase.RUNNING,
                progress = -1f,
                detail = "",
                updatedAtMs = clock(),
                heartbeatAtMs = clock()
            )
            opsById[opId] = started
            cancelRequested.remove(opId)
            logBuffers[opId] = ArrayDeque()
            lastPersistMs.remove(opId)
            store.save(started)
            publishLocked()
            val executor = executors[started.request.kind]
            if (executor == null) {
                finish(
                    opId,
                    OperationPhase.FAILED,
                    -1,
                    "No executor registered for ${started.request.kind}."
                )
                return null
            }
            return executor to started.request
        }
    }

    private suspend fun runOne(opId: String) {
        val pair = startOp(opId) ?: return
        val executor = pair.first
        val request = pair.second

        val heartbeat = scope.launch {
            while (true) {
                delay(HEARTBEAT_MS)
                synchronized(lock) {
                    val op = opsById[opId] ?: return@launch
                    if (op.phase != OperationPhase.RUNNING) return@launch
                    val beat = op.copy(heartbeatAtMs = clock())
                    opsById[opId] = beat
                    store.save(beat)
                }
            }
        }

        val outcome: OperationOutcome
        try {
            val ctx = OpContext(
                onLogLine = { line -> onLogLine(opId, line) },
                isCancelled = { synchronized(lock) { opId in cancelRequested } }
            )
            outcome = executor.execute(request, ctx)
        } catch (e: CancellationException) {
            // Scope shutdown (process death): leave the op RUNNING on disk so
            // the next boot's resumeStaleOnLoad re-queues it.
            heartbeat.cancel()
            throw e
        } catch (t: Throwable) {
            heartbeat.cancel()
            finish(
                opId, OperationPhase.FAILED, -1,
                "Guest exec failed: ${t.message?.take(200) ?: t.javaClass.simpleName}"
            )
            return
        }
        heartbeat.cancel()

        val cancelled = synchronized(lock) { opId in cancelRequested }
        when {
            cancelled -> finish(opId, OperationPhase.CANCELLED, outcome.exitCode, "Cancelled.")
            outcome.ok -> finish(
                opId, OperationPhase.COMPLETED, outcome.exitCode, outcome.message,
                completed = true
            )
            else -> finish(opId, OperationPhase.FAILED, outcome.exitCode, outcome.message)
        }
    }

    // ── streaming + terminal bookkeeping ────────────────────────────────────

    private fun onLogLine(opId: String, line: String) {
        val now = clock()
        synchronized(lock) {
            val buffer = logBuffers.getOrPut(opId) { ArrayDeque() }
            buffer.addLast(line)
            while (buffer.size > MAX_BUFFERED_LOG_LINES) buffer.removeFirst()

            val op = opsById[opId] ?: return
            if (op.phase != OperationPhase.RUNNING) return
            val parsed = OpProgressParser.parse(line)
            val trimmed = line.trim()
            val updated = op.copy(
                progress = parsed?.fraction ?: op.progress,
                detail = if (parsed != null || OpProgressParser.isDetailLine(trimmed)) {
                    trimmed.take(160)
                } else {
                    op.detail
                },
                logTail = logTailLocked(opId),
                updatedAtMs = now
            )
            opsById[opId] = updated
            publishLocked()

            val lastPersist = lastPersistMs[opId] ?: 0L
            if (now - lastPersist >= PERSIST_EVERY_MS) {
                lastPersistMs[opId] = now
                store.save(updated)
            }
        }
    }

    private fun finish(
        opId: String,
        phase: OperationPhase,
        exitCode: Int,
        message: String,
        completed: Boolean = false
    ) {
        synchronized(lock) {
            val op = opsById[opId] ?: return
            val updated = op.copy(
                phase = phase,
                progress = if (completed) 1f else op.progress,
                exitCode = exitCode,
                message = message,
                updatedAtMs = clock(),
                logTail = logTailLocked(opId)
            )
            opsById[opId] = updated
            cancelRequested.remove(opId)
            lastPersistMs.remove(opId)
            store.save(updated)
            pruneFinishedLocked()
            publishLocked()
        }
    }

    /** Keep only the [MAX_FINISHED_OPS] newest finished operations on disk. */
    private fun pruneFinishedLocked() {
        val finished = opsById.values
            .filter { it.finished }
            .sortedByDescending { it.createdAtMs }
        if (finished.size <= MAX_FINISHED_OPS) return
        finished.drop(MAX_FINISHED_OPS).forEach { op ->
            opsById.remove(op.id)
            logBuffers.remove(op.id)
            lastPersistMs.remove(op.id)
            store.delete(op.id)
        }
    }

    private fun logTailLocked(opId: String): List<String> =
        logBuffers[opId]?.toList()?.takeLast(VISIBLE_TAIL_LINES) ?: emptyList()

    private fun publishLocked() {
        operations.value = opsById.values.sortedByDescending { it.createdAtMs }.toList()
    }

    private suspend fun currentJob(): Job? = kotlin.coroutines.coroutineContext[Job]

    companion object {
        /** Concurrent guest runs app-wide (RAM-friendly for proot). */
        private const val RUN_SLOTS = 2

        /** RUNNING heartbeat interval — persisted for staleness detection. */
        private const val HEARTBEAT_MS = 5_000L

        /** Minimum gap between log-driven store writes per operation. */
        private const val PERSIST_EVERY_MS = 1_000L

        /** In-memory guest-output ring buffer per operation. */
        private const val MAX_BUFFERED_LOG_LINES = 400

        /** Log lines mirrored onto the live TrackedOperation snapshot. */
        private const val VISIBLE_TAIL_LINES = 40

        /** Finished operations kept in the list / store before pruning. */
        private const val MAX_FINISHED_OPS = 30
    }
}
