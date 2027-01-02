package com.openvm

import java.io.File

/**
 * Storage housekeeping for the per-environment Diagnostics screen (v1.13.0):
 * rootfs size accounting and a package-manager-aware cache clean.
 *
 * Everything runs on plain host files (size) or a single proot invocation
 * (clean) — no new guest state, nothing recorded in ContainerConfig.
 */
object StorageHousekeeping {

    /**
     * Best-effort recursive size of [root] in bytes (0 when unreadable).
     * Symlink targets are not followed; dir entries themselves don't count.
     */
    fun dirSizeBytes(root: File): Long = try {
        root.walkBottomUp()
            .filter { it.isFile }
            .sumOf { it.length() }
    } catch (_: Throwable) {
        0L
    }

    /**
     * Package-cache clean command for a package-manager family id, or null
     * when the family is unknown/source-based (the UI hides the button).
     *
     * All commands are failure-tolerant (`2>/dev/null; true`) — a partially
     * missing cache dir must never fail the whole run — and never touch user
     * data in /home or installed packages.
     */
    fun cleanCacheCommandFor(pmId: String): String? = when (pmId) {
        "apt" ->
            "apt-get clean 2>/dev/null; " +
                "rm -rf /var/lib/apt/lists/* 2>/dev/null; " +
                "mkdir -p /var/lib/apt/lists/partial 2>/dev/null; true"
        "pacman" ->
            "pacman -Sc --noconfirm 2>/dev/null; " +
                "rm -rf /var/cache/pacman/pkg/* 2>/dev/null; true"
        "dnf" -> "dnf clean all 2>/dev/null; true"
        "yum" -> "yum clean all 2>/dev/null; true"
        "apk" ->
            "apk cache clean 2>/dev/null; " +
                "rm -rf /var/cache/apk/* /etc/apk/cache/* 2>/dev/null; true"
        "zypper" -> "zypper clean --all 2>/dev/null; true"
        "xbps" -> "xbps-remove -O 2>/dev/null; true"
        else -> null
    }

    /** Human label for [bytes] ("312 MB", "1.4 GB"); "0 B" for non-positive. */
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(java.util.Locale.US, "%.1f GB", gb)
            mb >= 10.0 -> String.format(java.util.Locale.US, "%d MB", mb.toInt())
            kb >= 1.0 -> String.format(java.util.Locale.US, "%d KB", kb.toInt())
            else -> "$bytes B"
        }
    }
}
