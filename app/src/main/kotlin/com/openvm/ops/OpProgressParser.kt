package com.openvm.ops

/**
 * Best-effort progress extraction from guest package-manager output lines.
 *
 * Every supported manager prints some form of `n/m` counter while it works
 * (pacman `installing pkg (3/10)`, apk `(3/10) Installing pkg`,
 * dnf `[3/10] Installing pkg`, zypper `Installing: pkg (3/10)`); apt prints
 * no counters, so apt runs stay indeterminate and only feed the detail line
 * (Unpacking / Setting up …). Fractions are always clamped to 0.01..0.99 —
 * 1.0 is only ever set by the engine on COMPLETED.
 */
object OpProgressParser {

    /** A parsed counter: estimated fraction plus the line to show as detail. */
    data class Progress(val fraction: Float, val detail: String)

    private val pacman = Regex("""(?i)installing\s+\S+\s*\((\d+)/(\d+)\)""")
    private val apk = Regex("""(?i)\((\d+)/(\d+)\)\s*installing""")
    private val zypper = Regex("""(?i)installing:?\s+\S+\s*\((\d+)/(\d+)\)""")
    private val dnf = Regex("""(?i)\[(\d+)/(\d+)\]\s*\S+""")
    private val generic = Regex("""\((\d+)/(\d+)\)""")

    /** Counter-based fraction when the line carries an n/m progress pair. */
    fun parse(line: String): Progress? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        pacman.find(trimmed)?.let { return fraction(it, trimmed) }
        apk.find(trimmed)?.let { return fraction(it, trimmed) }
        zypper.find(trimmed)?.let { return fraction(it, trimmed) }
        dnf.find(trimmed)?.let { return fraction(it, trimmed) }
        // Generic (n/m) only counts on install-ish lines — "(1/2)" inside an
        // unrelated string must not move the bar.
        if (isDetailLine(trimmed)) {
            generic.find(trimmed)?.let { return fraction(it, trimmed) }
        }
        return null
    }

    /** True when the line is worth surfacing as the operation's detail text. */
    fun isDetailLine(line: String): Boolean {
        val lower = line.lowercase()
        return DETAIL_VERBS.any { lower.contains(it) }
    }

    private fun fraction(match: MatchResult, detail: String): Progress? {
        val current = match.groupValues[1].toIntOrNull() ?: return null
        val total = match.groupValues[2].toIntOrNull() ?: return null
        if (current <= 0 || total <= 0) return null
        val f = (current.toFloat() / total.toFloat()).coerceIn(0.01f, 0.99f)
        return Progress(f, detail.take(160))
    }

    private val DETAIL_VERBS = listOf(
        "unpacking", "setting up", "installing", "upgrading",
        "removing", "downgrading", "retrieving", "fetching",
        "resolving", "cleaning"
    )
}
