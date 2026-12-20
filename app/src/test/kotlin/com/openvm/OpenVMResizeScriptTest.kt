package com.openvm

import com.openvm.bootstrap.buildOpenVMResizeScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * openvm-resize.py is the X11 display-resize daemon written into
 * /usr/local/bin by BootstrapDisplayConfig (it keeps guest windows matched to
 * the root window size — it is NOT a disk-resize tool). Lock its shape and
 * compile-check it with python3 when available (suite precedent:
 * [VoidXbpsReposTest] already runs python3).
 */
class OpenVMResizeScriptTest {

    @Test
    fun resizeScriptIsAWindowResizeDaemonNotADiskTool() {
        val py = buildOpenVMResizeScript()
        assertTrue(py.startsWith("import ctypes"))
        // X11 plumbing: open display, query root geometry, move/resize children.
        assertTrue(py.contains("XOpenDisplay"))
        assertTrue(py.contains("XQueryTree"))
        assertTrue(py.contains("XMoveResizeWindow"))
        assertTrue(py.contains("XGetGeometry"))
        assertTrue(py.contains("XMapRaised"))
        // Poll loop with a small sleep; exits non-zero when DISPLAY is gone.
        assertTrue(py.contains("while True:"))
        assertTrue(py.contains("time.sleep"))
        assertTrue(py.contains("sys.exit(1)"))
        // Never any loop-device / resize2fs / disk surgery.
        assertTrue(!py.contains("resize2fs"))
        assertTrue(!py.contains("losetup"))
    }

    @Test
    fun resizeScriptCompilesWithPython3() {
        val available = try {
            ProcessBuilder("python3", "--version").start().waitFor() == 0
        } catch (_: java.io.IOException) {
            false
        }
        assumeTrue("python3 not available on this host", available)

        val dir = createTempDirectory("openvm-resize").toFile()
        try {
            val out = File(dir, "openvm-resize.py")
            out.writeText(buildOpenVMResizeScript())
            val p = ProcessBuilder("python3", "-m", "py_compile", out.absolutePath)
                .redirectErrorStream(true)
                .start()
            val err = p.inputStream.bufferedReader().readText()
            assertEquals("openvm-resize.py failed to compile:\n$err", 0, p.waitFor())
        } finally {
            dir.deleteRecursively()
        }
    }
}
