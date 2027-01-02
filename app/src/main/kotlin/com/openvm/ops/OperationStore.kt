package com.openvm.ops

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Disk persistence for tracked operations: one JSON file per operation under
 * a dedicated directory, written atomically (tmp + rename) so a process death
 * mid-write can never corrupt an existing entry.
 *
 * Pure JVM — no Android imports — so the engine's queue/executor logic and
 * this store are unit-testable without Robolectric.
 */
class OperationStore(private val dir: File) {

    /** Persist [op] atomically (bounded log tail). */
    fun save(op: TrackedOperation) {
        val target = fileFor(op.id) ?: return
        try {
            dir.mkdirs()
            val payload = JSONObject()
                .put("id", op.id)
                .put("phase", op.phase.name)
                .put("progress", op.progress.toDouble())
                .put("detail", op.detail)
                .put("createdAtMs", op.createdAtMs)
                .put("updatedAtMs", op.updatedAtMs)
                .put("heartbeatAtMs", op.heartbeatAtMs)
                .put("attempt", op.attempt)
                .put("exitCode", op.exitCode ?: JSONObject.NULL)
                .put("message", op.message)
                .put("logTail", JSONArray(op.logTail.takeLast(MAX_PERSISTED_LOG_LINES)))
                .put("request", op.request.toJson())
            val tmp = File(dir, op.id + ".json.tmp")
            tmp.writeText(payload.toString())
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
            // A failed persist never breaks the in-memory run; the next
            // heartbeat or phase change retries.
        }
    }

    /** Load every persisted operation; corrupt entries are skipped silently. */
    fun loadAll(): List<TrackedOperation> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?: return emptyList()
        return files.mapNotNull { file ->
            try {
                parse(file.readText())
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Remove the persisted file for [id] (no-op when absent). */
    fun delete(id: String) {
        fileFor(id)?.delete()
    }

    private fun parse(text: String): TrackedOperation? {
        val obj = JSONObject(text)
        val request = OperationRequest.fromJson(obj.getString("request")) ?: return null
        val phase = try {
            OperationPhase.valueOf(obj.getString("phase"))
        } catch (_: Exception) {
            OperationPhase.INTERRUPTED
        }
        return TrackedOperation(
            id = obj.getString("id"),
            request = request,
            phase = phase,
            progress = obj.optDouble("progress", -1.0).toFloat(),
            detail = obj.optString("detail", ""),
            createdAtMs = obj.optLong("createdAtMs", 0L),
            updatedAtMs = obj.optLong("updatedAtMs", 0L),
            heartbeatAtMs = obj.optLong("heartbeatAtMs", 0L),
            attempt = obj.optInt("attempt", 1),
            exitCode = if (obj.isNull("exitCode")) null else obj.optInt("exitCode"),
            message = obj.optString("message", ""),
            logTail = obj.optJSONArray("logTail")?.let { array ->
                List(array.length()) { i -> array.optString(i) }
            } ?: emptyList()
        )
    }

    /**
     * File for an operation id, or null when the id cannot be used as a safe
     * filename (operation ids are UUIDs; anything else is treated as corrupt).
     */
    private fun fileFor(id: String): File? {
        if (id.isEmpty() || id.length > 64) return null
        if (!id.all { it.isLetterOrDigit() || it == '-' }) return null
        return File(dir, "$id.json")
    }

    companion object {
        private const val MAX_PERSISTED_LOG_LINES = 120
    }
}
