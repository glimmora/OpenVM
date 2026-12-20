package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * "Restore always creates a NEW container" guarantee: the generated id must
 * never collide with a registered container or a leftover on-disk container
 * directory (restore wipes `containers/<id>/rootfs` before extracting).
 */
class ContainerRestoreFreshIdTest {

    @Test
    fun regeneratesWhenIdCollidesWithRegisteredContainer() {
        val gen = ArrayDeque(listOf("deadbeef", "cafe1234"))
        val id = ContainerManager.freshContainerId(
            existingIds = setOf("deadbeef", "00000000"),
            containersDir = null
        ) { gen.removeFirst() }
        assertEquals("cafe1234", id)
    }

    @Test
    fun regeneratesWhenIdCollidesWithLeftoverDirectoryOnDisk() {
        val dir = createTempDirectory("fresh-id").toFile()
        try {
            // Residue of a container whose deletion is still in flight (async).
            File(dir, "deadbeef").mkdirs()
            val gen = ArrayDeque(listOf("deadbeef", "f00dabcd"))
            val id = ContainerManager.freshContainerId(
                existingIds = emptySet(),
                containersDir = dir
            ) { gen.removeFirst() }
            assertEquals("f00dabcd", id)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun firstNonCollidingIdIsUsedAsIs() {
        val gen = ArrayDeque(listOf("abcd1234"))
        val id = ContainerManager.freshContainerId(
            existingIds = setOf("deadbeef"),
            containersDir = null
        ) { gen.removeFirst() }
        assertEquals("abcd1234", id)
    }

    @Test
    fun defaultGeneratorProducesDistinctIdsAcrossManyCalls() {
        val seen = HashSet<String>()
        repeat(64) {
            val id = ContainerManager.freshContainerId(existingIds = seen, containersDir = null)
            assertEquals("ids must be 8 chars", 8, id.length)
            seen.add(id)
        }
        assertEquals(64, seen.size)
    }
}
