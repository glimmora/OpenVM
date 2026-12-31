package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory

/**
 * ContainerCloneOps.copyRootfs: the two-pass rootfs copy behind clone
 * environment — tree/symlink fidelity, monotonic progress, cancellation
 * cleanup, and the skip rule for non-regular entries (sockets/fifos).
 */
class ContainerCloneOpsTest {

    /** Small but representative rootfs: dirs, files, abs/rel/dangling symlinks. */
    private fun makeSourceTree(root: File) {
        File(root, "etc").mkdirs()
        File(root, "root").mkdirs()
        File(root, "etc/motd").writeText("welcome to the clone\n")
        File(root, "root/launch.sh").writeText("#!/bin/sh\nexec sh\n")
        File(root, "root/launch.sh").setExecutable(true, false)
        // guest-absolute symlink targets must survive VERBATIM
        Files.createSymbolicLink(Paths.get(root.absolutePath, "bin"), Paths.get("/usr/bin"))
        // relative targets stay relative
        Files.createSymbolicLink(Paths.get(root.absolutePath, "lib"), Paths.get("usr/lib"))
        // dangling symlinks are still real rootfs content
        Files.createSymbolicLink(
            Paths.get(root.absolutePath, "oldkernel"),
            Paths.get("/nonexistent/vmlinux")
        )
    }

    @Test
    fun copiesFilesDirectoriesAndSymlinksVerbatim() {
        val source = createTempDirectory("clone-src").toFile()
        val targetParent = createTempDirectory("clone-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            makeSourceTree(source)
            assertTrue(ContainerCloneOps.copyRootfs(source, target, onProgress = { }))

            assertEquals("welcome to the clone\n", File(target, "etc/motd").readText())
            assertTrue(File(target, "root/launch.sh").isFile)
            assertTrue("executables stay executable", File(target, "root/launch.sh").canExecute())

            val binLink = Paths.get(target.absolutePath, "bin")
            assertTrue(Files.isSymbolicLink(binLink))
            assertEquals(
                "absolute target must stay absolute",
                "/usr/bin",
                Files.readSymbolicLink(binLink).toString()
            )
            val libLink = Paths.get(target.absolutePath, "lib")
            assertTrue(Files.isSymbolicLink(libLink))
            assertEquals(
                "relative target must stay verbatim",
                "usr/lib",
                Files.readSymbolicLink(libLink).toString()
            )
            val dangling = Paths.get(target.absolutePath, "oldkernel")
            assertTrue(Files.isSymbolicLink(dangling))
            assertEquals(
                "dangling target must be recreated as-is",
                "/nonexistent/vmlinux",
                Files.readSymbolicLink(dangling).toString()
            )
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun progressIsMonotonicFromZeroToOne() {
        val source = createTempDirectory("clone-prog").toFile()
        val targetParent = createTempDirectory("clone-prog-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            makeSourceTree(source)
            // enough entries that the ~1% steps emit several distinct ticks
            repeat(12) { File(source, "data$it.bin").writeText("payload-$it") }
            val seen = mutableListOf<Float>()
            assertTrue(ContainerCloneOps.copyRootfs(source, target, onProgress = { seen.add(it) }))

            assertEquals("progress starts at 0", 0f, seen.first())
            assertEquals("progress ends at 1", 1f, seen.last())
            seen.forEach { assertTrue("progress in [0,1]: $it", it in 0f..1f) }
            seen.zipWithNext().forEach { (a, b) ->
                assertTrue("progress must be monotonic: $a <= $b", a <= b)
            }
            assertTrue(
                "expected intermediate progress ticks, got $seen",
                seen.size > 2
            )
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun cancelFlagMidCopyCleansUpThePartialTarget() {
        val source = createTempDirectory("clone-cancel").toFile()
        val targetParent = createTempDirectory("clone-cancel-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            makeSourceTree(source)
            repeat(40) { File(source, "bulk$it.bin").writeText("x") }
            var cancelRequested = false
            val ok = ContainerCloneOps.copyRootfs(
                source,
                target,
                onProgress = { if (it >= 0.2f) cancelRequested = true },
                isCancelled = { cancelRequested }
            )
            assertFalse("cancelled copy must report failure", ok)
            assertFalse(
                "partial target must be cleaned up after cancel",
                target.exists()
            )
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun cancelThrownFromTheProgressCallbackCleansUpThePartialTarget() {
        val source = createTempDirectory("clone-throw").toFile()
        val targetParent = createTempDirectory("clone-throw-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            makeSourceTree(source)
            repeat(40) { File(source, "bulk$it.bin").writeText("x") }
            val ok = ContainerCloneOps.copyRootfs(source, target, onProgress = { fraction ->
                if (fraction >= 0.2f) throw ContainerCloneOps.CloneCancelledException()
            })
            assertFalse(ok)
            assertFalse(
                "partial target must be cleaned up after a CloneCancelledException",
                target.exists()
            )
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun skipsFifosAndUnixSocketsButKeepsRegularFiles() {
        val source = createTempDirectory("clone-special").toFile()
        val targetParent = createTempDirectory("clone-special-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            File(source, "etc").mkdirs()
            File(source, "etc/keep.txt").writeText("keep me")

            val fifo = File(source, "run.pipe")
            val mkfifoExit = ProcessBuilder("mkfifo", fifo.absolutePath)
                .start()
                .waitFor()
            assumeTrue("mkfifo is unavailable in this environment", mkfifoExit == 0)
            assertTrue("test setup: fifo created", fifo.exists())

            val socketPath = File(source, "run.sock")
            val bindExit = ProcessBuilder(
                "python3",
                "-c",
                "import socket,sys; s=socket.socket(socket.AF_UNIX); s.bind(sys.argv[1])",
                socketPath.absolutePath
            ).start().waitFor()
            assumeTrue("python3 AF_UNIX bind is unavailable in this environment", bindExit == 0)
            assertTrue("test setup: socket created", socketPath.exists())

            assertTrue(ContainerCloneOps.copyRootfs(source, target, onProgress = { }))
            assertFalse("fifos are not clonable content", File(target, "run.pipe").exists())
            assertFalse("sockets are not clonable content", File(target, "run.sock").exists())
            assertEquals("regular files still copied", "keep me", File(target, "etc/keep.txt").readText())
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun missingOrNonDirectorySourceReturnsFalse() {
        val targetParent = createTempDirectory("clone-nosrc-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            val missing = File(targetParent, "does-not-exist")
            assertFalse(ContainerCloneOps.copyRootfs(missing, target, onProgress = { }))
            val plainFile = File.createTempFile("clone-plain", ".txt")
            try {
                plainFile.writeText("not a directory")
                assertFalse(ContainerCloneOps.copyRootfs(plainFile, target, onProgress = { }))
            } finally {
                plainFile.delete()
            }
            assertFalse("nothing may be created for an invalid source", target.exists())
        } finally {
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun preservesExecutableBitsAndModificationTimes() {
        val source = createTempDirectory("clone-perm").toFile()
        val targetParent = createTempDirectory("clone-perm-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            val script = File(source, "root/launch.sh")
            script.parentFile?.mkdirs()
            script.writeText("#!/bin/sh\n")
            script.setExecutable(true, false)
            val mtime = 1_700_000_123_000L
            script.setLastModified(mtime)

            assertTrue(ContainerCloneOps.copyRootfs(source, target, onProgress = { }))
            val copied = File(target, "root/launch.sh")
            assertTrue("executable bit must survive the copy", copied.canExecute())
            assertEquals("mtime must survive the copy", mtime, copied.lastModified())
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }
}
