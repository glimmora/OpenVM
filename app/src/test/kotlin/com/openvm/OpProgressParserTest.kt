package com.openvm

import com.openvm.ops.OpProgressParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpProgressParserTest {

    @Test
    fun pacmanCounterParses() {
        val progress = OpProgressParser.parse("installing firefox (3/10)")!!
        assertEquals(0.3f, progress.fraction, 0.001f)
        assertEquals("installing firefox (3/10)", progress.detail)
    }

    @Test
    fun apkCounterParses() {
        val progress = OpProgressParser.parse("(3/10) Installing firefox")!!
        assertEquals(0.3f, progress.fraction, 0.001f)
    }

    @Test
    fun dnfCounterParses() {
        val progress = OpProgressParser.parse("[3/10] Installing firefox-123.0-1")!!
        assertEquals(0.3f, progress.fraction, 0.001f)
    }

    @Test
    fun zypperCounterParses() {
        val progress = OpProgressParser.parse("Installing: firefox (3/10)")!!
        assertEquals(0.3f, progress.fraction, 0.001f)
    }

    @Test
    fun genericCounterOnInstallLineParses() {
        val progress = OpProgressParser.parse("Progress (2/5) installing packages")!!
        assertEquals(0.4f, progress.fraction, 0.001f)
    }

    @Test
    fun versionNumbersDoNotParse() {
        assertNull(OpProgressParser.parse("Setting up firefox (1.2.3-4)"))
    }

    @Test
    fun plainLineDoesNotParse() {
        assertNull(OpProgressParser.parse("some unrelated guest output line"))
    }

    @Test
    fun zeroIndexDoesNotParse() {
        assertNull(OpProgressParser.parse("(0/10) Installing firefox"))
    }

    @Test
    fun fractionIsClampedBelowOne() {
        val progress = OpProgressParser.parse("installing firefox (10/10)")!!
        assertEquals(0.99f, progress.fraction, 0.001f)
    }

    @Test
    fun isDetailLineMatchesPackageManagerVerbs() {
        assertTrue(OpProgressParser.isDetailLine("Unpacking firefox (123.0-1)"))
        assertTrue(OpProgressParser.isDetailLine("Setting up nodejs"))
        assertTrue(OpProgressParser.isDetailLine("Retrieving 3 of 10 packages"))
        assertFalse(OpProgressParser.isDetailLine("random text without verbs"))
    }
}
