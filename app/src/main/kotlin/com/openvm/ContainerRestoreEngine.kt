package com.openvm

import android.content.Context
import android.util.Log
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Shared backup-archive restore logic used by:
 *  - Settings → Restore ([BackupRestoreService])
 *  - New container install from golden image ([Bootstrap])
 *
 * Implementation is split across Restore* extension files to stay under the
 * 1000-line project limit; this class holds context + companion utilities.
 */
class ContainerRestoreEngine(internal val context: Context) {

    companion object {
        internal const val TAG = "ContainerRestoreEngine"

        /**
         * True if [dir] is a host-readable XKB tree Lorie can actually load.
         * Empty or broken symlink trees must NOT be passed as XKB_CONFIG_ROOT —
         * that aborts the server before it binds filesystem socket X0.
         */
        fun isValidXkbTree(dir: File): Boolean {
            if (!dir.exists()) return false
            return try {
                val can = dir.canonicalFile
                can.isDirectory && (
                    File(can, "rules").isDirectory ||
                        File(can, "symbols").isDirectory ||
                        File(can, "keycodes").isDirectory
                    )
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Arch (and some other rolling images) ship `usr/share/X11/xkb` as an
         * **absolute** symlink to `/usr/share/xkeyboard-config-2`. That works
         * inside proot, but Lorie and the Wayland compositor run as Android
         * host processes: they resolve the symlink against the device root, so
         * `/usr/share/...` does not exist → X server never creates X0 (blank
         * desktop) and Wayland crashes while loading keymaps.
         *
         * Convert absolute xkb symlinks to relative ones under [rootfs].
         * Same idea as Local Desktop's `fix_xkb_symlink`.
         *
         * @return host path to a readable XKB config directory, or null
         */
        fun fixAndResolveXkbConfigRoot(rootfs: File, onLog: (String) -> Unit = {}): String? {
            if (!rootfs.isDirectory) return null
            val preferred = listOf(
                "usr/share/xkeyboard-config-2",
                "usr/share/xkeyboard-config",
                "usr/share/X11/xkb"
            )
            val classic = File(rootfs, "usr/share/X11/xkb")
            val parent = classic.parentFile ?: File(rootfs, "usr/share/X11")

            fun linkClassicTo(targetUnderRootfs: File): Boolean {
                return try {
                    if (!isValidXkbTree(targetUnderRootfs)) return false
                    parent.mkdirs()
                    val rel = parent.toPath().relativize(targetUnderRootfs.toPath()).toString()
                    val path = classic.toPath()
                    Files.deleteIfExists(path)
                    Files.createSymbolicLink(path, Paths.get(rel))
                    onLog("Fixed XKB symlink: X11/xkb → $rel")
                    Log.i(TAG, "Fixed xkb symlink ${classic.absolutePath} -> $rel")
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "linkClassicTo: ${e.message}")
                    false
                }
            }

            try {
                val path = classic.toPath()
                if (Files.isSymbolicLink(path)) {
                    val target = Files.readSymbolicLink(path)
                    val absGuest = target.toString()
                    if (target.isAbsolute) {
                        val underRootfs = when {
                            absGuest.startsWith("/usr/share/") ->
                                File(rootfs, absGuest.removePrefix("/"))
                            absGuest.startsWith("usr/share/") ->
                                File(rootfs, absGuest)
                            else -> null
                        }
                        if (underRootfs != null && isValidXkbTree(underRootfs)) {
                            linkClassicTo(underRootfs)
                        } else {
                            onLog("⚠ Absolute XKB symlink points outside rootfs: $absGuest")
                            Log.w(TAG, "xkb absolute symlink target missing under rootfs: $absGuest")
                        }
                    } else if (!isValidXkbTree(classic)) {
                        onLog("⚠ XKB relative symlink unreadable on host: $absGuest")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fixAndResolveXkbConfigRoot symlink fix: ${e.message}")
            }

            if (!isValidXkbTree(classic)) {
                for (rel in listOf("usr/share/xkeyboard-config-2", "usr/share/xkeyboard-config")) {
                    val cand = File(rootfs, rel)
                    if (isValidXkbTree(cand) && linkClassicTo(cand)) break
                }
            }

            for (rel in preferred) {
                val f = File(rootfs, rel)
                if (!isValidXkbTree(f)) continue
                try {
                    val can = f.canonicalFile
                    val rootCan = rootfs.canonicalFile
                    if (can.isDirectory && can.absolutePath.startsWith(rootCan.absolutePath)) {
                        Log.i(TAG, "XKB_CONFIG_ROOT → ${can.absolutePath}")
                        return can.absolutePath
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "XKB resolve $rel: ${e.message}")
                }
            }
            onLog("! No host-readable XKB tree (install: pacman -S --needed xkeyboard-config)")
            Log.w(TAG, "No valid XKB tree under ${rootfs.absolutePath}")
            return null
        }

        /**
         * Guest-side user-local dirs that common installers use (OpenCode, cargo, pip, npm, …).
         * Relative to guest home (e.g. /home/OpenVM).
         */
        val USER_LOCAL_BIN_SUFFIXES: List<String> = listOf(
            ".local/bin",
            "bin",
            ".opencode/bin",
            ".cargo/bin",
            ".npm-global/bin",
            ".npm/bin",
            "go/bin",
            ".bun/bin",
            ".deno/bin",
            ".local/share/fnm"
        )

        /**
         * Non-FHS store bin dirs (NixOS, Guix) in PATH priority order.
         * These distros keep binaries in store profiles instead of FHS dirs;
         * the profiles themselves are usually symlinks into /nix/store or
         * /gnu/store, so membership is checked with [guestPathExists].
         */
        internal val NON_FHS_STORE_BINS: List<String> = listOf(
            "/run/current-system/sw/bin",
            "/nix/var/nix/profiles/system/sw/bin",
            "/nix/var/nix/profiles/default/bin",
            "/root/.nix-profile/bin",
            "/root/.config/guix/current/bin",
            "/var/guix/profiles/per-user/root/current-guix/bin"
        )

        /** Max symlink hops [guestPathExists] follows before giving up. */
        internal const val MAX_SYMLINK_HOPS = 10

        /**
         * True if [guestPath] — a guest-namespace path such as
         * "/root/.nix-profile/bin" — resolves to an existing directory under
         * [rootfs] when symlinks are interpreted *in-guest*.
         *
         * Rootfs symlinks are often absolute in guest terms
         * (run/current-system → /nix/store/abc…-nixos-system), so a plain
         * host-side lookup (getCanonicalPath / File.isDirectory) misses them:
         * the OS resolves the target against the Android root, which has no
         * /nix. This walks the path component by component and re-anchors every
         * symlink target at the guest root (absolute target) or at the link's
         * parent dir (relative target), following chains up to
         * [MAX_SYMLINK_HOPS] hops. Links escaping the rootfs (→ /proc, /dev, …)
         * simply fail the host-side existence check and yield false.
         *
         * Pure JVM — no Android API — so unit tests can exercise it directly.
         */
        internal fun guestPathExists(rootfs: File, guestPath: String?): Boolean {
            if (guestPath.isNullOrBlank() || !rootfs.isDirectory) return false
            val pending = ArrayDeque(
                guestPath.trim().split('/').filter { it.isNotEmpty() && it != "." }
            )
            var current = "" // guest-relative path consumed so far ("" = guest root)
            var hops = 0
            while (pending.isNotEmpty()) {
                val component = pending.removeFirst()
                current = if (current.isEmpty()) component else "$current/$component"
                val hostFile = File(rootfs, current)
                if (!Files.isSymbolicLink(hostFile.toPath())) continue
                if (hops >= MAX_SYMLINK_HOPS) return false
                val target = try {
                    Files.readSymbolicLink(hostFile.toPath()).toString()
                } catch (_: Exception) {
                    return false
                }
                if (target.isBlank()) return false
                hops++
                val base = if (target.startsWith("/")) "" else current.substringBeforeLast("/", "")
                current = ""
                val resolved = normalizeGuestRelPath("$base/$target")
                resolved.split('/').filter { it.isNotEmpty() }.reversed().forEach {
                    pending.addFirst(it)
                }
            }
            return current.isNotEmpty() && File(rootfs, current).isDirectory
        }

        /**
         * Lexically normalize a guest-relative path: collapse "//" and ".",
         * resolve ".." by popping the previous segment, clamp at the guest root
         * (".." above the root resolves to the root, like inside proot).
         */
        private fun normalizeGuestRelPath(path: String): String {
            val parts = ArrayDeque<String>()
            for (seg in path.split('/')) {
                if (seg.isEmpty() || seg == ".") continue
                if (seg == "..") {
                    if (parts.isNotEmpty()) parts.removeLast()
                } else {
                    parts.addLast(seg)
                }
            }
            return parts.joinToString("/")
        }

        /**
         * Build PATH for a guest session: existing user-local bins first, then
         * existing non-FHS store bins ([NON_FHS_STORE_BINS], NixOS/Guix), then
         * the classic system dirs. [rootfs] is the host path to the container
         * root; [homeDir] is the guest home (e.g. /home/OpenVM). Only dirs that
         * already exist are prepended, so plain FHS images keep the exact
         * system-only PATH. [openvm-path.sh] also re-scans on login/prompt
         * when new dirs appear.
         */
        fun buildGuestPath(rootfs: File, homeDir: String): String {
            val system =
                "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            val storeBins = NON_FHS_STORE_BINS.filter { guestPathExists(rootfs, it) }
            val prefix = if (homeDir.isBlank() || homeDir == "/") {
                storeBins
            } else {
                val homeRel = homeDir.trimStart('/')
                val localBins = USER_LOCAL_BIN_SUFFIXES.mapNotNull { suffix ->
                    val guest = "$homeDir/$suffix"
                    val host = File(rootfs, "$homeRel/$suffix")
                    if (host.isDirectory) guest else null
                }
                localBins + storeBins
            }
            return if (prefix.isEmpty()) system else prefix.joinToString(":") + ":" + system
        }
    }

    /** Host helpers directory (legacy; nested proot path no longer used). */
    fun hostHelpersDir(): File = File(context.filesDir, "pl_helpers").apply { mkdirs() }
}
