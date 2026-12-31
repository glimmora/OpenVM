package com.openvm

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Persistent setup/install log store ("no more silently swallowed failures").
 *
 * The in-memory buffer in [SetupForegroundService] dies with the process; a
 * release build then has nothing to show when the user taps "View logs" after a
 * crash. This object appends every setup log line to
 * `filesDir/logs/setup-<containerId|general>.log` so the last install's tail
 * survives process death, app restarts and OOM kills.
 *
 * Thread-safety: all file mutations happen inside a single [lock]. Rotation:
 * once a log file grows past [MAX_LOG_BYTES] its last [ROTATE_KEEP_LINES]
 * lines are moved into the sibling `.1` file (which is overwritten) and the
 * active file is reset — combined history therefore stays bounded at ~512KB
 * while always keeping the most recent 256KB readable.
 *
 * Context resolution: call [ensure] with any context (activities, services or
 * the Application). When [ensure] was not called yet, the Application instance
 * is resolved reflectively from ActivityThread, so early callers (e.g. the
 * setup foreground service) work without any registration order dependency.
 */
object SetupLogPersistor {

    private const val TAG = "SetupLogPersistor"

    /** Rotate the active log once it exceeds 256KB. */
    private const val MAX_LOG_BYTES: Long = 256L * 1024L

    /** Tail lines kept when rotating into the `.1` file. */
    private const val ROTATE_KEEP_LINES = 200

    /** Bucket used when no container id is known. */
    private const val GENERAL_BUCKET = "general"

    private val lock = Any()

    @Volatile
    private var appContext: Context? = null

    /** Log the missing-context case only once instead of on every call. */
    @Volatile
    private var warnedNoContext = false

    /**
     * Register the application context used to resolve `filesDir`.
     * Safe to call from any thread, any number of times.
     */
    fun ensure(context: Context?) {
        if (context == null) return
        val app = try {
            context.applicationContext ?: context
        } catch (e: Exception) {
            Log.w(TAG, "ensure: applicationContext unavailable: ${e.message}")
            context
        }
        if (appContext == null) {
            appContext = app
            Log.d(TAG, "ensure: app context registered")
        }
    }

    /** Active log file: `filesDir/logs/setup-<containerId|general>.log`. */
    private fun logFileFor(context: Context, containerId: String?): File {
        val logsDir = File(context.filesDir, "logs")
        if (!logsDir.isDirectory) logsDir.mkdirs()
        return File(logsDir, "setup-${bucketOf(containerId)}.log")
    }

    /** Rotated tail: `<file>.1`. */
    private fun rotatedFileFor(file: File): File = File(file.parentFile, file.name + ".1")

    private fun bucketOf(containerId: String?): String {
        val raw = containerId?.trim().orEmpty()
        if (raw.isEmpty()) return GENERAL_BUCKET
        val sanitized = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return sanitized.ifEmpty { GENERAL_BUCKET }
    }

    private fun resolveContext(): Context? {
        appContext?.let { return it }
        // Fallback: pull the live Application from ActivityThread so early
        // service calls work without an ensure() registration.
        val fallback: Context? = try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val currentApplication = activityThread.getDeclaredMethod("currentApplication")
            currentApplication.invoke(null) as? Context
        } catch (t: Throwable) {
            null
        }
        if (fallback != null) {
            appContext = fallback
            return fallback
        }
        if (!warnedNoContext) {
            warnedNoContext = true
            Log.w(TAG, "no app context available — call ensure(context) before using the persistor; lines are dropped")
        }
        return null
    }

    /**
     * Append one log line to the container's persisted log. Multi-line input
     * is normalized to one row per line; blank rows are dropped.
     */
    fun append(containerId: String?, line: String) {
        if (line.isBlank()) return
        val context = resolveContext() ?: return
        synchronized(lock) {
            try {
                val file = logFileFor(context, containerId)
                FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                    line.split('\n').forEach { row ->
                        val clean = row.replace("\r", "").trimEnd()
                        if (clean.isNotEmpty()) {
                            writer.write(clean)
                            writer.write("\n")
                        }
                    }
                }
                if (file.length() > MAX_LOG_BYTES) {
                    rotateLocked(file)
                }
            } catch (t: Throwable) {
                // Never crash a setup/repair flow because logging failed — but
                // never stay silent about it either.
                Log.e(TAG, "append(${bucketOf(containerId)}) failed: ${t.message}", t)
            }
        }
    }

    /** Read the last [maxLines] persisted lines (rotated tail + active file). */
    fun tail(containerId: String?, maxLines: Int = 400): List<String> {
        if (maxLines <= 0) return emptyList()
        val context = resolveContext() ?: return emptyList()
        synchronized(lock) {
            val file = logFileFor(context, containerId)
            val rotated = rotatedFileFor(file)
            val current = readLinesSafe(file)
            val previous = if (rotated.isFile) readLinesSafe(rotated) else emptyList()
            return (previous + current).takeLast(maxLines)
        }
    }

    /** Delete the persisted log (active + rotated `.1`) for the bucket. */
    fun clear(containerId: String?) {
        val context = resolveContext() ?: return
        synchronized(lock) {
            val file = logFileFor(context, containerId)
            val rotated = rotatedFileFor(file)
            try {
                if (file.exists() && !file.delete()) {
                    Log.w(TAG, "clear: could not delete ${file.absolutePath}")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "clear(${file.name}) failed: ${t.message}")
            }
            try {
                if (rotated.exists() && !rotated.delete()) {
                    Log.w(TAG, "clear: could not delete ${rotated.absolutePath}")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "clear(${rotated.name}) failed: ${t.message}")
            }
        }
    }

    /**
     * Move the last [ROTATE_KEEP_LINES] lines into the `.1` file and reset the
     * active file. Caller must hold [lock].
     */
    private fun rotateLocked(file: File) {
        try {
            val tail = readLinesSafe(file).takeLast(ROTATE_KEEP_LINES)
            val rotated = rotatedFileFor(file)
            if (tail.isEmpty()) {
                file.delete()
                Log.d(TAG, "rotate(${file.name}): emptied blank log")
                return
            }
            rotated.writeText(tail.joinToString("\n") + "\n", Charsets.UTF_8)
            file.delete()
            Log.d(TAG, "rotate(${file.name}): kept ${tail.size} lines in ${rotated.name}")
        } catch (t: Throwable) {
            Log.w(TAG, "rotate(${file.name}) failed: ${t.message}")
        }
    }

    private fun readLinesSafe(file: File): List<String> {
        if (!file.isFile) return emptyList()
        return try {
            file.readLines(Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.w(TAG, "readLines(${file.name}) failed: ${t.message}")
            emptyList()
        }
    }
}
