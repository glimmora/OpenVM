package com.openvm.ui.components

import android.content.SharedPreferences
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ui.theme.Cyan
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.utils.performKeyHaptic

/** Preference key: shortcut bar layout, "1" = single scrollable row, "2" = two rows. */
const val PREF_SPECIAL_KEYS_BAR_ROWS = "specialKeysBarRows"

/**
 * Rows the shortcut bar should show for [prefs] (1 or 2). Unknown / missing
 * values fall back to the classic single row.
 */
fun specialKeysBarRows(prefs: SharedPreferences?): Int {
    val raw = prefs?.getString(PREF_SPECIAL_KEYS_BAR_ROWS, "1") ?: "1"
    return raw.trim().toIntOrNull()?.coerceIn(1, 2) ?: 1
}

/** Height of the shortcut bar for [rows] rows — matches the GuiScreen key bar box. */
fun specialKeysBarHeightDp(rows: Int): Dp = if (rows >= 2) 92.dp else 48.dp

/**
 * Data class representing a single special key button.
 */
internal data class SpecialKey(
    val label: String,
    val keyName: String,
    val isArrow: Boolean = false,
    val isToggle: Boolean = false
)

/** Every key of the bar, in display order (two-row mode splits this list in half). */
private val specialKeys: List<SpecialKey> = listOf(
    SpecialKey("◀", "LEFT", isArrow = true),
    SpecialKey("▲", "UP", isArrow = true),
    SpecialKey("▼", "DOWN", isArrow = true),
    SpecialKey("▶", "RIGHT", isArrow = true),
    SpecialKey("ENTER", "ENTER"),
    SpecialKey("CTRL", "CTRL", isToggle = true),
    SpecialKey("ALT", "ALT", isToggle = true),
    SpecialKey("SHIFT", "SHIFT", isToggle = true),
    SpecialKey("ESC", "ESC"),
    SpecialKey("TAB", "TAB"),
    SpecialKey("FN", "FN"),
    SpecialKey("HOM", "HOME"),
    SpecialKey("END", "END"),
    SpecialKey("PGU", "PGUP"),
    SpecialKey("PGD", "PGDN"),
    SpecialKey("INS", "INS"),
    SpecialKey("DEL", "DEL"),
    SpecialKey("^C", "COPY"),
    SpecialKey("^V", "PASTE"),
    SpecialKey("^S", "SAVE")
)

/** Keys per visual row: one scrollable row, or a 10 + 10 split for two rows. */
internal fun specialKeyRows(rows: Int): List<List<SpecialKey>> =
    if (rows >= 2) {
        specialKeys.chunked((specialKeys.size + 1) / 2)
    } else {
        listOf(specialKeys)
    }

/**
 * Special key buttons for terminal/GUI extra keys (navigation, Esc, Shift, …).
 *
 * One row (default) scrolls horizontally like the old XML HorizontalScrollView.
 * Two rows ([rows] = 2, Settings → Keyboard → Shortcut bar rows) splits the
 * keys 10 + 10 into two stacked scrollable rows so Esc / Tab / arrows are
 * visible without scrolling.
 *
 * @param modifier Modifier applied to the root layout
 * @param onKeyPressed Callback invoked with the key name when a key is pressed
 * @param ctrlActive Whether CTRL toggle is active (shown in Cyan)
 * @param altActive Whether ALT toggle is active (shown in Cyan)
 * @param shiftActive Whether SHIFT toggle is active (shown in Cyan)
 * @param rows 1 (single scrolling row) or 2 (two stacked rows)
 */
@Composable
fun SpecialKeysBar(
    modifier: Modifier = Modifier,
    onKeyPressed: (keyName: String) -> Unit = {},
    ctrlActive: Boolean = false,
    altActive: Boolean = false,
    shiftActive: Boolean = false,
    accentColor: androidx.compose.ui.graphics.Color = Cyan,
    textColor: androidx.compose.ui.graphics.Color = TextSecondary,
    rows: Int = 1
) {
    val keyRows = specialKeyRows(rows)

    if (keyRows.size == 1) {
        SpecialKeyRow(
            keys = keyRows[0],
            modifier = modifier,
            onKeyPressed = onKeyPressed,
            ctrlActive = ctrlActive,
            altActive = altActive,
            shiftActive = shiftActive,
            accentColor = accentColor,
            textColor = textColor
        )
        return
    }

    Column(modifier = modifier.fillMaxWidth()) {
        keyRows.forEachIndexed { index, keys ->
            SpecialKeyRow(
                keys = keys,
                modifier = Modifier.fillMaxWidth(),
                onKeyPressed = onKeyPressed,
                ctrlActive = ctrlActive,
                altActive = altActive,
                shiftActive = shiftActive,
                accentColor = accentColor,
                textColor = textColor
            )
            if (index < keyRows.lastIndex) {
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}

@Composable
private fun SpecialKeyRow(
    keys: List<SpecialKey>,
    modifier: Modifier,
    onKeyPressed: (keyName: String) -> Unit,
    ctrlActive: Boolean,
    altActive: Boolean,
    shiftActive: Boolean,
    accentColor: androidx.compose.ui.graphics.Color,
    textColor: androidx.compose.ui.graphics.Color
) {
    val context = LocalContext.current
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        keys.forEach { key ->
            val isActive = when (key.keyName) {
                "CTRL" -> ctrlActive
                "ALT" -> altActive
                "SHIFT" -> shiftActive
                else -> false
            }
            val buttonColor = if (isActive) accentColor else textColor
            val fontSize = if (key.isArrow) 14.sp else 12.sp
            val fontFamily = if (key.isArrow) null else FontFamily.Default

            TextButton(
                onClick = {
                    context.performKeyHaptic()
                    onKeyPressed(key.keyName)
                },
                modifier = Modifier
                    .width(48.dp)
                    .height(40.dp),
            ) {
                Text(
                    text = key.label,
                    color = buttonColor,
                    fontSize = fontSize,
                    fontFamily = fontFamily,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
        }
    }
}
