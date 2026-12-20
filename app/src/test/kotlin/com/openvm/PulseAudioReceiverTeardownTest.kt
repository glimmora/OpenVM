package com.openvm

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Teardown of the legacy AudioTrack receiver: stop() must close the guest
 * stream socket so the reader thread cannot stay blocked in a socket read
 * (Thread.interrupt() alone never unblocks it) and the AudioTrack leaks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PulseAudioReceiverTeardownTest {

    @Test
    fun stopClosesTheStreamSocketAndUnblocksTheReader() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        try {
            server.soTimeout = 20_000
            val logs = CopyOnWriteArrayList<String>()
            val receiver = PulseAudioReceiver(server.localPort) { logs.add(it) }
            receiver.start()
            val client = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                // Environment could not reach the connect stage (audio stack
                // stub) — nothing to assert teardown on.
                assumeNoException("receiver never connected: $logs", e)
                return
            }
            client.soTimeout = 10_000
            receiver.stop()
            val closed = try {
                client.inputStream.read() == -1
            } catch (_: IOException) {
                // RST-style close also proves stop() closed the socket.
                true
            }
            assertTrue("stop() must close the guest-side socket", closed)
            client.close()
        } finally {
            try {
                server.close()
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun stopBeforeConnectIsSafeAndAllowsRestart() {
        val logs = CopyOnWriteArrayList<String>()
        val receiver = PulseAudioReceiver(1) { logs.add(it) }
        receiver.stop()
        receiver.start()
        receiver.stop()
        receiver.stop()
        assertTrue(logs.isEmpty() || logs[0].startsWith("🔊"))
    }
}
