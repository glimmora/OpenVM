package com.openvm

import com.openvm.ui.components.ExtraKey
import com.openvm.ui.components.ExtraKeysLayout
import com.openvm.ui.components.defaultPanelKeys
import com.openvm.ui.components.defaultTopKeys
import com.openvm.ui.components.keysRevision
import com.openvm.ui.components.loadExtraKeysLayout
import com.openvm.ui.components.resetExtraKeysLayout
import com.openvm.ui.components.saveExtraKeysLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraKeysLayoutPersistenceTest {

    @Test
    fun loadDefaultsWhenEmpty() {
        val prefs = InMemorySharedPreferences()
        val layout = loadExtraKeysLayout(prefs)
        assertEquals(defaultTopKeys().map { it.keyName }, layout.topKeys.map { it.keyName })
        assertEquals(defaultPanelKeys().map { it.keyName }, layout.panelKeys.map { it.keyName })
    }

    @Test
    fun saveAndLoadRoundTrip() {
        val prefs = InMemorySharedPreferences()
        val custom = ExtraKeysLayout(
            topKeys = listOf(
                ExtraKey("t1", "TAB", "TAB"),
                ExtraKey("t2", "ESC", "ESC")
            ),
            panelKeys = listOf(
                ExtraKey("p1", "^C", "^C"),
                ExtraKey("p2", "HOME", "HOME")
            )
        )
        val beforeRev = keysRevision(prefs)
        saveExtraKeysLayout(prefs, custom)
        assertTrue(keysRevision(prefs) >= beforeRev)

        val loaded = loadExtraKeysLayout(prefs)
        assertEquals(listOf("TAB", "ESC"), loaded.topKeys.map { it.keyName })
        assertEquals(listOf("^C", "HOME"), loaded.panelKeys.map { it.keyName })
    }

    @Test
    fun resetRestoresDefaults() {
        val prefs = InMemorySharedPreferences()
        saveExtraKeysLayout(
            prefs,
            ExtraKeysLayout(
                topKeys = listOf(ExtraKey("x", "X", "X")),
                panelKeys = listOf(ExtraKey("y", "Y", "Y"))
            )
        )
        val reset = resetExtraKeysLayout(prefs)
        assertEquals(defaultTopKeys().size, reset.topKeys.size)
        assertEquals(defaultPanelKeys().size, reset.panelKeys.size)
        val reloaded = loadExtraKeysLayout(prefs)
        assertEquals(defaultTopKeys().map { it.keyName }, reloaded.topKeys.map { it.keyName })
    }
}
