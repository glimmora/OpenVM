package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Producer/consumer backpressure for the PTY ring buffer: a writer blocks
 * while full, resumes once the reader drains, and close() unblocks everyone.
 */
class TerminalByteQueueBackpressureTest {

    @Test
    fun writerBlocksWhileFullThenCompletesAfterDrain() {
        val q = TerminalByteQueue(64)
        val small = ByteArray(48)
        small.fill(1)
        assertTrue(q.write(small, 0, small.size))

        val secondHalf = ByteArray(48)
        secondHalf.fill(2)
        val wrote = CountDownLatch(1)
        val writer = Thread {
            // 96 bytes into a 64-slot queue: the writer must block mid-write.
            assertTrue(q.write(secondHalf, 0, secondHalf.size))
            wrote.countDown()
        }.also { it.start() }

        // Give the writer a moment to block on the full queue.
        Thread.sleep(150)
        assertEquals(64, q.read(ByteArray(64), block = false))

        assertTrue(wrote.await(5, TimeUnit.SECONDS))
        writer.join(TimeUnit.SECONDS.toMillis(5))
        assertFalse(writer.isAlive)

        val rest = ByteArray(96)
        val n = q.read(rest, block = false)
        assertEquals(32, n) // remaining 96 - 64 drained bytes
        assertTrue(rest.copyOf(n).all { it == 2.toByte() })
    }

    @Test
    fun closeUnblocksWriterAndReaderSeesEofAfterDrain() {
        // The queue floors its capacity at 64 slots — fill all of them so the
        // writer genuinely blocks instead of completing into spare room.
        val q = TerminalByteQueue(64)
        val full = ByteArray(64)
        assertTrue(q.write(full, 0, full.size))

        val result = arrayOf(true)
        val writer = Thread {
            // Queue is full and will be closed — write must fail, not hang.
            result[0] = q.write(ByteArray(8), 0, 8)
        }.also { it.start() }

        Thread.sleep(100)
        q.close()
        writer.join(TimeUnit.SECONDS.toMillis(5))
        assertFalse(writer.isAlive)
        assertFalse(result[0])

        // Buffered bytes are still readable after close; then EOF.
        assertEquals(64, q.read(ByteArray(128), block = false))
        assertEquals(-1, q.read(ByteArray(128), block = false))
    }

    @Test
    fun blockedReaderIsWokenByWrite() {
        val q = TerminalByteQueue(16)
        val got = CountDownLatch(1)
        val reader = Thread {
            val n = q.read(ByteArray(8), block = true)
            if (n == 3) got.countDown()
        }.also { it.start() }

        Thread.sleep(100)
        assertTrue(q.write("abc".toByteArray(), 0, 3))
        assertTrue(got.await(5, TimeUnit.SECONDS))
        reader.join(TimeUnit.SECONDS.toMillis(5))
        assertFalse(reader.isAlive)
    }

    @Test
    fun partialWritesAcrossMultipleWraparoundsPreserveOrder() {
        val q = TerminalByteQueue(8)
        val drainedHere = ByteArray(8)
        for (round in 0 until 50) {
            val chunk = "r$round-".toByteArray()
            // Write then drain each round so head/tail keep wrapping.
            val t = Thread { assertTrue(q.write(chunk, 0, chunk.size)) }.also { it.start() }
            t.join(1000)
            assertFalse(t.isAlive)
            val sb = StringBuilder()
            while (true) {
                val n = q.read(drainedHere, block = false)
                if (n <= 0) break
                sb.append(String(drainedHere, 0, n, Charsets.UTF_8))
            }
            assertEquals("r$round-", sb.toString())
        }
    }
}
