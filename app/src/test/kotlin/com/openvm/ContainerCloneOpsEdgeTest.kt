package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * ContainerCloneOps edge cases beyond the main copy suite: an empty source
 * tree still clones successfully with full 0→1 progress, and a progress
 * callback that throws at the very start aborts before anything is created.
 */
class ContainerCloneOpsEdgeTest {

    @Test
    fun emptySourceDirectoryClonesSuccessfully() {
        val source = createTempDirectory("clone-empty-src").toFile()
        val targetParent = createTempDirectory("clone-empty-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            val progress = mutableListOf<Float>()
            assertTrue(ContainerCloneOps.copyRootfs(source, target, onProgress = { progress.add(it) }))

            assertTrue("empty rootfs dir is still a valid clone", target.isDirectory)
            assertEquals("progress starts at 0", 0f, progress.first())
            assertEquals("progress ends at 1", 1f, progress.last())
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }

    @Test
    fun progressCallbackThrowingAtStartAbortsBeforeCreatingAnything() {
        val source = createTempDirectory("clone-throw0-src").toFile()
        val targetParent = createTempDirectory("clone-throw0-dst").toFile()
        val target = File(targetParent, "rootfs")
        try {
            File(source, "etc").mkdirs()
            File(source, "etc/motd").writeText("never copied\n")

            val ok = ContainerCloneOps.copyRootfs(source, target, onProgress = {
                throw ContainerCloneOps.CloneCancelledException()
            })

            assertFalse("an immediate cancel must fail the copy", ok)
            assertFalse("nothing may be created at the destination", target.exists())
            assertEquals("source stays untouched", "never copied\n", File(source, "etc/motd").readText())
        } finally {
            source.deleteRecursively()
            targetParent.deleteRecursively()
        }
    }
}
