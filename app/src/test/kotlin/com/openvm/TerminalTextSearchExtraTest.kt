package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Extra find/token/URL edge cases for [TerminalTextSearch].
 */
class TerminalTextSearchExtraTest {

    @Test
    fun findAllTracksLineIndexesAcrossLines() {
        val text = "alpha\nbeta alpha\ngamma"
        val matches = TerminalTextSearch.findAll(text, "ALPHA")
        assertEquals(2, matches.size)
        assertEquals(0, matches[0].lineIndex)
        assertEquals(0, matches[0].start)
        assertEquals(5, matches[0].end)
        assertEquals(1, matches[1].lineIndex)
        assertEquals(11, matches[1].start)
    }

    @Test
    fun findAllHandlesNeedleLongerThanHaystackAndEmpty() {
        assertTrue(TerminalTextSearch.findAll("ab", "abcdef").isEmpty())
        assertTrue(TerminalTextSearch.findAll("", "abc").isEmpty())
        assertTrue(TerminalTextSearch.findAll("abc", "").isEmpty())
    }

    @Test
    fun findAllReportsOverlappingAdjacentMatches() {
        val matches = TerminalTextSearch.findAll("aaaa", "aa")
        assertEquals(2, matches.size)
        assertEquals(0, matches[0].start)
        assertEquals(2, matches[1].start)
    }

    @Test
    fun extractTokenAtBoundaries() {
        val line = "ls -la /tmp"
        val (one, oneRange) = TerminalTextSearch.extractTokenAt(line, 0)
        assertEquals("ls" to (0..1), one to oneRange)
        val (mid, _) = TerminalTextSearch.extractTokenAt(line, 5) // inside "-la"
        assertEquals("-la", mid)
        val (last, lastRange) = TerminalTextSearch.extractTokenAt(line, line.length - 1)
        assertEquals("/tmp" to (7..10), last to lastRange)
        // One past the end probes the last char (cursor often sits there).
        val (past, _) = TerminalTextSearch.extractTokenAt(line, line.length)
        assertEquals("/tmp", past)
    }

    @Test
    fun extractTokenAtAllWhitespaceReturnsEmpty() {
        val (token, range) = TerminalTextSearch.extractTokenAt("   ", 1)
        assertEquals("", token)
        assertEquals(IntRange.EMPTY, range)
    }

    @Test
    fun urlSpanAfterEqualsSignIsFound() {
        // '=' right before the URL still yields a correct, bounded span.
        val span = TerminalTextSearch.findUrlSpanAt("go=https://example.com/x now", 6)
        assertEquals("https://example.com/x", span?.url)
        assertEquals(3, span?.start)
        assertEquals(24, span?.endExclusive)
    }

    @Test
    fun urlDetectionStripsTrailingSentencePunctuation() {
        assertEquals("https://a.dev", TerminalTextSearch.findUrlAt("see https://a.dev.", 8))
        assertEquals("https://a.dev", TerminalTextSearch.findUrlAt("see (https://a.dev) ok", 9))
    }

    @Test
    fun bareWwwUrlsNormalizeToHttps() {
        val span = TerminalTextSearch.findUrlSpanAt("go www.example.com now", 5)
        assertEquals("https://www.example.com", span?.url)
    }

    @Test
    fun nonUrlLinesReturnNull() {
        assertNull(TerminalTextSearch.findUrlAt("plain text here", 6))
        assertNull(TerminalTextSearch.findUrlAt("", 0))
    }

    @Test
    fun findAllUrlSpansLeftToRightNonOverlapping() {
        val spans = TerminalTextSearch.findAllUrlSpans(
            "a https://one.io/x and www.two.org, end"
        )
        assertEquals(2, spans.size)
        assertEquals("https://one.io/x", spans[0].url)
        assertEquals("https://www.two.org", spans[1].url)
        assertTrue(spans[0].endExclusive <= spans[1].start)
    }
}
