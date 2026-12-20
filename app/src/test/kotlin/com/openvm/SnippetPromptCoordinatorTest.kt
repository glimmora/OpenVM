package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Snippet variable-prompt trigger logic: no-variable snippets inject directly,
 * variable snippets open the prompt, and submit/cancel keep state sane.
 */
class SnippetPromptCoordinatorTest {

    private val injected = mutableListOf<String>()

    private fun coordinator() = SnippetPromptCoordinator { cmd -> injected.add(cmd) }

    @Test
    fun snippetWithoutVariablesInjectsImmediately() {
        val c = coordinator()
        c.executeSnippet(SnippetEntity(id = "s1", title = "Disk Usage", command = "df -h"))
        assertNull(c.activeSnippetPrompt.value)
        assertEquals(listOf("df -h"), injected)
    }

    @Test
    fun snippetWithVariablesOpensPromptInsteadOfInjecting() {
        val c = coordinator()
        c.executeSnippet(
            SnippetEntity(
                id = "s2",
                title = "Python HTTP Server",
                command = "python3 -m http.server {{port}}",
                variablesString = "port"
            )
        )
        assertTrue(injected.isEmpty())
        val state = c.activeSnippetPrompt.value
        assertEquals("s2", state?.snippet?.id)
        assertEquals(listOf("port"), state?.variablesNeeded)
        assertTrue(state?.valuesProvided.isNullOrEmpty())
    }

    @Test
    fun variablesListIsTrimmedAndBlankEntriesDropped() {
        val c = coordinator()
        c.executeSnippet(
            SnippetEntity(
                id = "s3",
                title = "Copy",
                command = "cp {{src}} {{dst}}",
                variablesString = " src , , dst ,  "
            )
        )
        assertEquals(listOf("src", "dst"), c.activeSnippetPrompt.value?.variablesNeeded)
    }

    @Test
    fun submitExpandsVariablesAndClosesPrompt() {
        val c = coordinator()
        c.executeSnippet(
            SnippetEntity(
                id = "s4",
                title = "Serve",
                command = "python3 -m http.server {{port}} --bind {{addr}}",
                variablesString = "port,addr"
            )
        )
        c.submitSnippetVariables(mapOf("port" to "8080", "addr" to "127.0.0.1"))
        assertEquals(
            listOf("python3 -m http.server 8080 --bind 127.0.0.1"),
            injected
        )
        assertNull(c.activeSnippetPrompt.value)
    }

    @Test
    fun cancelClosesPromptWithoutInjecting() {
        val c = coordinator()
        c.executeSnippet(
            SnippetEntity(
                id = "s5",
                title = "Serve",
                command = "python3 -m http.server {{port}}",
                variablesString = "port"
            )
        )
        c.cancelSnippetPrompt()
        assertNull(c.activeSnippetPrompt.value)
        assertTrue(injected.isEmpty())
    }

    @Test
    fun submitWithoutActivePromptIsANoOp() {
        val c = coordinator()
        c.submitSnippetVariables(mapOf("port" to "8080"))
        assertNull(c.activeSnippetPrompt.value)
        assertTrue(injected.isEmpty())
    }
}
