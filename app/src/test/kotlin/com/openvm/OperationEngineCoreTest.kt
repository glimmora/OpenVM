package com.openvm

import com.openvm.ops.OpContext
import com.openvm.ops.OpPayloads
import com.openvm.ops.OperationEngineCore
import com.openvm.ops.OperationExecutor
import com.openvm.ops.OperationKind
import com.openvm.ops.OperationOutcome
import com.openvm.ops.OperationPhase
import com.openvm.ops.OperationRequest
import com.openvm.ops.OperationStore
import com.openvm.ops.TrackedOperation
import com.openvm.ops.newOperationId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class OperationEngineCoreTest {

    private lateinit var dir: File
    private lateinit var store: OperationStore
    private lateinit var scope: CoroutineScope
    private lateinit var engine: OperationEngineCore

    @Before
    fun setUp() {
        dir = createTempDirectory(prefix = "openvm-engine-test").toFile()
        store = OperationStore(dir)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = OperationEngineCore(
            store = store,
            scope = scope,
            rootfsPathResolver = { containerId -> "/tmp/fake-rootfs-$containerId" }
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    /** Controllable fake guest runner: records runs, can emit lines and gate completion. */
    private class FakeExecutor(
        private val emitLines: List<String> = emptyList(),
        private val gate: CompletableDeferred<Unit>? = null,
        private val outcome: () -> OperationOutcome
    ) : OperationExecutor {

        override val supportedKinds: Set<OperationKind> =
            setOf(OperationKind.SOFTWARE_INSTALL, OperationKind.SOFTWARE_REMOVE)

        val invocations = java.util.Collections.synchronizedList(mutableListOf<OperationRequest>())

        @Volatile
        private var entered = false

        @Volatile
        var overlapDetected = false
            private set

        override suspend fun execute(request: OperationRequest, ctx: OpContext): OperationOutcome {
            if (entered) overlapDetected = true
            entered = true
            try {
                invocations.add(request)
                delay(30)
                emitLines.forEach { ctx.onLogLine(it) }
                gate?.await()
                return outcome()
            } finally {
                entered = false
            }
        }
    }

    private fun request(
        kind: OperationKind = OperationKind.SOFTWARE_INSTALL,
        containerId: String = "c1"
    ): OperationRequest = OperationRequest(
        kind = kind,
        containerId = containerId,
        title = "Test op",
        payloadJson = OpPayloads.software(listOf("firefox"), emptyList())
    )

    private suspend fun awaitCond(timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Condition not met within ${timeoutMs}ms")
            }
            delay(10)
        }
    }

    private fun phaseOf(id: String): OperationPhase =
        engine.operations.value.first { it.id == id }.phase

    @Test
    fun enqueueRunsToCompletionAndPersists() = runBlocking {
        val executor = FakeExecutor { OperationOutcome(true, 0, "Installed 2 package(s).") }
        engine.attachExecutor(executor)

        val id = engine.enqueue(request())

        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.COMPLETED } }
        val op = engine.operations.value.first { it.id == id }
        assertEquals("Installed 2 package(s).", op.message)
        assertEquals(1f, op.progress)
        assertEquals(1, op.attempt)

        val persisted = store.loadAll().first { it.id == id }
        assertEquals(OperationPhase.COMPLETED, persisted.phase)
        assertEquals("Installed 2 package(s).", persisted.message)
    }

    @Test
    fun sameContainerBatchesNeverOverlap() = runBlocking {
        val executor = FakeExecutor { OperationOutcome(true, 0, "done") }
        engine.attachExecutor(executor)

        val first = engine.enqueue(request(kind = OperationKind.SOFTWARE_INSTALL, containerId = "c1"))
        val second = engine.enqueue(request(kind = OperationKind.SOFTWARE_REMOVE, containerId = "c1"))

        awaitCond { engine.operations.value.all { it.finished } }

        assertFalse(executor.overlapDetected)
        assertEquals(2, executor.invocations.size)
        assertEquals(OperationPhase.COMPLETED, phaseOf(first))
        assertEquals(OperationPhase.COMPLETED, phaseOf(second))
    }

    @Test
    fun cancelQueuedSkipsExecution() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate = gate) { OperationOutcome(true, 0, "done") }
        engine.attachExecutor(executor)

        val first = engine.enqueue(request(kind = OperationKind.SOFTWARE_INSTALL, containerId = "c1"))
        awaitCond { engine.operations.value.any { it.id == first && it.phase == OperationPhase.RUNNING } }
        val second = engine.enqueue(request(kind = OperationKind.SOFTWARE_REMOVE, containerId = "c1"))

        engine.cancel(second)

        awaitCond { engine.operations.value.any { it.id == second && it.phase == OperationPhase.CANCELLED } }
        gate.complete(Unit)
        awaitCond { engine.operations.value.any { it.id == first && it.phase == OperationPhase.COMPLETED } }
        assertEquals(1, executor.invocations.size)
    }

    @Test
    fun failureOutcomeMapsToFailedWithExitCode() = runBlocking {
        val executor = FakeExecutor { OperationOutcome(false, 7, "pm exited with code 7") }
        engine.attachExecutor(executor)

        val id = engine.enqueue(request())

        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.FAILED } }
        val op = engine.operations.value.first { it.id == id }
        assertEquals(7, op.exitCode)
        assertEquals("pm exited with code 7", op.message)
    }

    @Test
    fun retryReRunsFailedOperationWithNextAttempt() = runBlocking {
        var calls = 0
        val executor = FakeExecutor {
            calls += 1
            if (calls == 1) OperationOutcome(false, 1, "boom") else OperationOutcome(true, 0, "ok")
        }
        engine.attachExecutor(executor)

        val id = engine.enqueue(request())
        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.FAILED } }

        engine.retry(id)

        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.COMPLETED } }
        val op = engine.operations.value.first { it.id == id }
        assertEquals(2, op.attempt)
        assertEquals("ok", op.message)
        assertEquals(2, executor.invocations.size)
    }

    @Test
    fun dismissRefusesActiveAndRemovesFinished() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate = gate) { OperationOutcome(true, 0, "done") }
        engine.attachExecutor(executor)

        val id = engine.enqueue(request())
        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.RUNNING } }

        engine.dismiss(id)
        assertTrue(engine.operations.value.any { it.id == id })

        gate.complete(Unit)
        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.COMPLETED } }

        engine.dismiss(id)
        assertFalse(engine.operations.value.any { it.id == id })
        assertFalse(store.loadAll().any { it.id == id })
    }

    @Test
    fun duplicateEnqueueWhileActiveReturnsSameId() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate = gate) { OperationOutcome(true, 0, "done") }
        engine.attachExecutor(executor)

        val first = engine.enqueue(request())
        awaitCond { engine.operations.value.any { it.id == first && it.phase == OperationPhase.RUNNING } }

        val second = engine.enqueue(request())

        assertEquals(first, second)
        gate.complete(Unit)
        awaitCond { engine.operations.value.any { it.id == first && it.phase == OperationPhase.COMPLETED } }
        assertEquals(1, executor.invocations.size)
    }

    @Test
    fun resumeStaleRequeuesRunningOperationWithNextAttempt() = runBlocking {
        // Persist a RUNNING op as if the process died mid-run.
        val stale = TrackedOperation(
            id = newOperationId(),
            request = request(),
            phase = OperationPhase.RUNNING,
            attempt = 1
        )
        store.save(stale)

        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate = gate) { OperationOutcome(true, 0, "done") }
        engine.attachExecutor(executor)

        engine.loadPersisted()
        engine.resumeStaleOnLoad()

        awaitCond {
            engine.operations.value.any { it.id == stale.id && it.phase == OperationPhase.RUNNING }
        }
        val op = engine.operations.value.first { it.id == stale.id }
        assertEquals(2, op.attempt)

        gate.complete(Unit)
        awaitCond {
            engine.operations.value.any { it.id == stale.id && it.phase == OperationPhase.COMPLETED }
        }
    }

    @Test
    fun logLinesStreamInOrder() = runBlocking {
        val lines = listOf("Get:1 http://mirror firefox", "Unpacking firefox", "Setting up firefox")
        val executor = FakeExecutor(emitLines = lines) { OperationOutcome(true, 0, "done") }
        engine.attachExecutor(executor)

        val id = engine.enqueue(request())

        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.COMPLETED } }
        assertEquals(lines, engine.logLines(id))
        val op = engine.operations.value.first { it.id == id }
        assertTrue(op.logTail.containsAll(lines))
    }

    @Test
    fun cancelRunningReturnsRootfsPathToKill() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate = gate) { OperationOutcome(false, 137, "killed") }
        engine.attachExecutor(executor)

        val id = engine.enqueue(request(containerId = "c9"))
        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.RUNNING } }

        val killPath = engine.cancel(id)

        assertEquals("/tmp/fake-rootfs-c9", killPath)
        gate.complete(Unit)
        awaitCond { engine.operations.value.any { it.id == id && it.phase == OperationPhase.CANCELLED } }
        assertNotNull(engine.operations.value.first { it.id == id }.message)
    }
}
