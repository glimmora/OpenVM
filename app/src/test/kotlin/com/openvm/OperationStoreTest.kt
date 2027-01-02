package com.openvm

import com.openvm.ops.OperationKind
import com.openvm.ops.OperationPhase
import com.openvm.ops.OperationRequest
import com.openvm.ops.OperationStore
import com.openvm.ops.OpPayloads
import com.openvm.ops.TrackedOperation
import com.openvm.ops.newOperationId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class OperationStoreTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = createTempDirectory(prefix = "openvm-store-test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun op(
        phase: OperationPhase = OperationPhase.RUNNING,
        exitCode: Int? = null
    ): TrackedOperation = TrackedOperation(
        id = newOperationId(),
        request = OperationRequest(
            kind = OperationKind.SOFTWARE_INSTALL,
            containerId = "container-1",
            title = "Installing software",
            payloadJson = OpPayloads.software(listOf("firefox", "nodejs"), listOf("sl"))
        ),
        phase = phase,
        progress = 0.42f,
        detail = "Setting up firefox",
        createdAtMs = 111L,
        updatedAtMs = 222L,
        heartbeatAtMs = 333L,
        attempt = 2,
        exitCode = exitCode,
        message = "",
        logTail = listOf("line-a", "line-b")
    )

    @Test
    fun saveLoadRoundTripsEveryField() {
        val store = OperationStore(dir)
        val original = op()
        store.save(original)

        val loaded = store.loadAll().single()

        assertEquals(original.id, loaded.id)
        assertEquals(original.request.kind, loaded.request.kind)
        assertEquals(original.request.containerId, loaded.request.containerId)
        assertEquals(original.request.title, loaded.request.title)
        assertEquals(original.request.payloadJson, loaded.request.payloadJson)
        assertEquals(original.phase, loaded.phase)
        assertEquals(original.progress, loaded.progress)
        assertEquals(original.detail, loaded.detail)
        assertEquals(original.createdAtMs, loaded.createdAtMs)
        assertEquals(original.updatedAtMs, loaded.updatedAtMs)
        assertEquals(original.heartbeatAtMs, loaded.heartbeatAtMs)
        assertEquals(original.attempt, loaded.attempt)
        assertEquals(original.exitCode, loaded.exitCode)
        assertEquals(original.message, loaded.message)
        assertEquals(original.logTail, loaded.logTail)
    }

    @Test
    fun roundTripKeepsExitCodeWhenPresent() {
        val store = OperationStore(dir)
        store.save(op(phase = OperationPhase.FAILED, exitCode = 7))

        val loaded = store.loadAll().single()

        assertEquals(OperationPhase.FAILED, loaded.phase)
        assertEquals(7, loaded.exitCode)
    }

    @Test
    fun corruptFilesAreSkipped() {
        val store = OperationStore(dir)
        store.save(op())
        File(dir, "garbage.json").writeText("{not json")

        assertEquals(1, store.loadAll().size)
    }

    @Test
    fun deleteRemovesPersistedFile() {
        val store = OperationStore(dir)
        val original = op()
        store.save(original)

        store.delete(original.id)

        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun atomicSaveLeavesNoTmpGarbage() {
        val store = OperationStore(dir)
        repeat(3) { store.save(op()) }

        val names = dir.listFiles()!!.map { it.name }
        assertTrue(names.none { it.endsWith(".tmp") })
        assertEquals(3, names.count { it.endsWith(".json") })
    }

    @Test
    fun logTailIsPersistedBounded() {
        val store = OperationStore(dir)
        val original = op().copy(
            logTail = (1..500).map { "log-$it" }
        )
        store.save(original)

        val loaded = store.loadAll().single()

        assertEquals(120, loaded.logTail.size)
        assertEquals("log-381", loaded.logTail.first())
        assertEquals("log-500", loaded.logTail.last())
    }
}
