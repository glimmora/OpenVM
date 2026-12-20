package com.openvm

import com.openvm.util.getSafeBoolean
import com.openvm.util.getSafeFloat
import com.openvm.util.getSafeString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PrefsHelper self-healing: when a preference was persisted with the wrong
 * type (e.g. an older build stored a String where a Float is now expected),
 * getSafe* must not only coerce the value for this read — it must migrate the
 * stored value to the correct type so subsequent typed reads stop throwing.
 */
class PrefsHelperMigrationTest {

    @Test
    fun getSafeFloatMigratesStringToFloatInStorage() {
        val prefs = InMemorySharedPreferences()
        prefs.putRaw("terminal_font_size", "14.5")

        assertEquals(14.5f, prefs.getSafeFloat("terminal_font_size", 12f), 0.001f)
        // Migration persisted: a plain typed read no longer throws.
        assertEquals(14.5f, prefs.getFloat("terminal_font_size", 12f), 0.001f)
    }

    @Test
    fun getSafeFloatMigratesIntToFloatInStorage() {
        val prefs = InMemorySharedPreferences()
        prefs.putRaw("scale", 150)

        assertEquals(150f, prefs.getSafeFloat("scale", 100f), 0.001f)
        assertEquals(150f, prefs.getFloat("scale", 100f), 0.001f)
    }

    @Test
    fun getSafeBooleanMigratesNumberToStringToBooleanInStorage() {
        val prefs = InMemorySharedPreferences()
        prefs.putRaw("fullscreen", 1)
        assertTrue(prefs.getSafeBoolean("fullscreen", false))
        // After migration the value is a real Boolean.
        assertEquals(true, prefs.getBoolean("fullscreen", false))

        prefs.putRaw("keyboard_v2", "true")
        assertTrue(prefs.getSafeBoolean("keyboard_v2", false))
        assertEquals(true, prefs.getBoolean("keyboard_v2", false))
    }

    @Test
    fun getSafeStringMigratesNonStringToStringInStorage() {
        val prefs = InMemorySharedPreferences()
        prefs.putRaw("openvm_theme", 7)

        assertEquals("7", prefs.getSafeString("openvm_theme", "system"))
        assertEquals("7", prefs.getString("openvm_theme", "system"))
    }

    @Test
    fun wrongTypeThatCannotCoerceFallsBackAndReWritesDefault() {
        val prefs = InMemorySharedPreferences()
        prefs.putRaw("not_a_number", "abc")

        assertEquals(12f, prefs.getSafeFloat("not_a_number", 12f), 0.001f)
        // Unparseable values are migrated to the default (documented behavior:
        // the editor re-write runs even when coercion fails).
        assertEquals(12f, prefs.getFloat("not_a_number", 99f), 0.001f)
    }
}
