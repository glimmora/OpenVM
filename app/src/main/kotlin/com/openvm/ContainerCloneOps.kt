package com.openvm

import android.util.Log
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributes

/**
 * File-tree copy used by [ContainerManager.cloneContainer].
 *
 * Single seam so clone callers never walk the rootfs tree themselves. The
 * implementation:
 *  - gates on free disk space (source size x 1.1 vs usable space),
 *  - copies directories / regular files with a 64 KB stream and a progress
 *    fraction throttled to ~1% steps (by entry count),
 *  - recreates symlinks with the target string verbatim (guest-absolute
 *    targets like `/bin -> usr/bin` stay absolute, never relativized),
 *  - skips non-regular entries (sockets, fifos, devices) with a debug log,
 *  - supports cancellation and cleans up the partial copy on failure.
 *
 * Cancellation: pass [isCancelled] when the caller can wire it through.
 * Callers that cannot (the [ContainerManager.cloneContainer] seam passes only
 * [onProgress]) may simply throw from the [onProgress] lambda — every progress
 * tick runs inside this method's guard, so the throw unwinds here, the partial
 * target is deleted, and `false` is returned.
 */
object ContainerCloneOps {

    private const val TAG = "ContainerCloneOps"
    private const val BUFFER_BYTES = 64 * 1024
    private const val SIZE_HEADROOM_DIVISOR = 10L // needed = totalBytes + 10%

    /** Marker the UI throws from [copyRootfs.onProgress] to abort a clone. */
    class CloneCancelledException : RuntimeException("Clone cancelled by user")

    /** Internal abort used when [isCancelled] fires mid-walk. */
    private class WalkCancelledException : RuntimeException("Clone walk cancelled")

    @JvmStatic
    fun copyRootfs(
        source: File,
        target: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        if (!source.isDirectory) {
            Log.e(TAG, "copyRootfs: source is not a directory: ${source.absolutePath}")
            return false
        }
        try {
            onProgress(0f)
        } catch (t: Throwable) {
            Log.w(TAG, "copyRootfs: progress callback rejected at start: ${t.message}")
            return false
        }

        // ── Pass 1: measure the tree (entry count + regular-file bytes). ──
        val totalEntries: Long
        val totalBytes: Long
        try {
            val stats = measureTree(source)
            totalEntries = stats.first
            totalBytes = stats.second
        } catch (t: Throwable) {
            Log.e(TAG, "copyRootfs: failed to measure source tree", t)
            return false
        }

        // ── Disk-space gate: need ~1.1x the source size at the destination. ──
        val needed = totalBytes + (totalBytes / SIZE_HEADROOM_DIVISOR)
        val usable = firstExistingAncestor(target).usableSpace
        if (needed > usable) {
            Log.e(
                TAG,
                "copyRootfs: not enough free space at ${target.absolutePath} — " +
                    "need about ${needed / (1024L * 1024L)} MB (1.1x of " +
                    "${totalBytes / (1024L * 1024L)} MB), have ${usable / (1024L * 1024L)} MB"
            )
            return false
        }
        Log.i(
            TAG,
            "copyRootfs: cloning ${source.absolutePath} -> ${target.absolutePath} " +
                "($totalEntries entries, ${totalBytes / (1024L * 1024L)} MB)"
        )

        // ── Pass 2: copy the tree. ──
        val srcPath = source.toPath()
        val dstPath = target.toPath()
        val copied = longArrayOf(0L)
        val lastPct = intArrayOf(-1)

        fun reportProgress() {
            val pct = if (totalEntries > 0) {
                ((copied[0] * 100L) / totalEntries).toInt()
            } else {
                100
            }.coerceIn(0, 100)
            if (pct != lastPct[0]) {
                lastPct[0] = pct
                onProgress(pct / 100f)
            }
        }

        try {
            Files.createDirectories(dstPath)
            Files.walkFileTree(srcPath, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (isCancelled()) throw WalkCancelledException()
                    val dest = dstPath.resolve(srcPath.relativize(dir).toString())
                    Files.createDirectories(dest)
                    copyPosixPermissions(dir, dest)
                    copied[0]++
                    reportProgress()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (isCancelled()) throw WalkCancelledException()
                    val dest = dstPath.resolve(srcPath.relativize(file).toString())
                    when {
                        attrs.isSymbolicLink -> {
                            // Recreate with the target string VERBATIM — guest-absolute
                            // targets (e.g. /bin -> usr/bin) must stay absolute.
                            val linkTarget = Files.readSymbolicLink(file).toString()
                            try {
                                Files.createSymbolicLink(dest, Paths.get(linkTarget))
                            } catch (t: Throwable) {
                                Log.w(TAG, "copyRootfs: symlink $file -> $linkTarget: ${t.message}")
                            }
                        }
                        attrs.isRegularFile -> {
                            copyRegularFile(file, dest)
                        }
                        else -> {
                            // Sockets, fifos, devices and other special files are not
                            // clonable content; skip them but keep the copy going.
                            Log.d(TAG, "copyRootfs: skipping special file: $file")
                        }
                    }
                    copied[0]++
                    reportProgress()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    // Attributes could not be read (e.g. dangling symlink follow).
                    // Retry with NOFOLLOW so broken symlinks still clone verbatim.
                    return try {
                        val nofollow = Files.readAttributes(
                            file,
                            BasicFileAttributes::class.java,
                            LinkOption.NOFOLLOW_LINKS
                        )
                        if (nofollow.isSymbolicLink) {
                            val dest = dstPath.resolve(srcPath.relativize(file).toString())
                            val linkTarget = Files.readSymbolicLink(file).toString()
                            try {
                                Files.createSymbolicLink(dest, Paths.get(linkTarget))
                            } catch (t: Throwable) {
                                Log.w(TAG, "copyRootfs: symlink $file -> $linkTarget: ${t.message}")
                            }
                            copied[0]++
                            reportProgress()
                            FileVisitResult.CONTINUE
                        } else {
                            Log.w(TAG, "copyRootfs: cannot visit $file: ${exc.message}")
                            FileVisitResult.CONTINUE
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "copyRootfs: cannot visit $file: ${exc.message}")
                        FileVisitResult.CONTINUE
                    }
                }
            })
        } catch (t: Throwable) {
            val cancelled = t is WalkCancelledException || t is CloneCancelledException || isCancelled()
            if (cancelled) {
                Log.w(TAG, "copyRootfs: cancelled — ${t.message}")
            } else {
                Log.e(TAG, "copyRootfs: copy failed", t)
            }
            ContainerManager.safeDeleteRecursively(target)
            return false
        }

        try {
            onProgress(1f)
        } catch (_: Throwable) {
            // A late cancel tick after the last entry must not fail a finished copy.
        }
        Log.i(TAG, "copyRootfs: clone of ${source.name} complete (${copied[0]} entries)")
        return true
    }

    /** Counts entries and sums regular-file sizes without following symlinks. */
    private fun measureTree(source: File): Pair<Long, Long> {
        val entries = longArrayOf(0L)
        val bytes = longArrayOf(0L)
        Files.walkFileTree(source.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                entries[0]++
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                entries[0]++
                if (attrs.isRegularFile) {
                    bytes[0] += attrs.size()
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // Unreadable entries still exist for the copy pass; count them so
                // the progress denominator is stable between the two walks.
                entries[0]++
                return FileVisitResult.CONTINUE
            }
        })
        return entries[0] to bytes[0]
    }

    /** Streams one regular file with a 64 KB buffer, then carries POSIX bits. */
    private fun copyRegularFile(source: Path, dest: Path) {
        try {
            dest.parent?.let { Files.createDirectories(it) }
            Files.newInputStream(source).use { input ->
                Files.newOutputStream(dest).use { output ->
                    copyWithBuffer(input, output)
                }
            }
            copyPosixPermissions(source, dest)
            copyLastModified(source, dest)
        } catch (t: Throwable) {
            // A single unreadable file (race with a live session, EACCES on a
            // chattr'd entry) must not kill the whole clone.
            Log.w(TAG, "copyRootfs: file $source: ${t.message}")
        }
    }

    private fun copyWithBuffer(input: java.io.InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
        output.flush()
    }

    /** Executable bits are load-bearing in a rootfs; copy rwx when possible. */
    private fun copyPosixPermissions(source: Path, dest: Path) {
        try {
            val perms = Files.readAttributes(
                source,
                PosixFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS
            ).permissions()
            Files.setPosixFilePermissions(dest, perms)
        } catch (_: Throwable) {
            // Not POSIX or not permitted — default umask bits stay.
        }
    }

    private fun copyLastModified(source: Path, dest: Path) {
        try {
            val mtime = Files.readAttributes(
                source,
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS
            ).lastModifiedTime().toMillis()
            dest.toFile().setLastModified(mtime)
        } catch (_: Throwable) {
        }
    }

    /** [File.getUsableSpace] returns 0 for paths that do not exist yet. */
    private fun firstExistingAncestor(file: File): File {
        var probe = file
        while (!probe.exists() && probe.parentFile != null) {
            probe = probe.parentFile
        }
        return probe
    }
}
