package com.openvm.ops

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Tracked background operations — the shared vocabulary of the operation
 * engine stack.
 *
 * Large guest-side batches (software install / remove, desktop install /
 * remove) no longer run inside a sheet's `rememberCoroutineScope`: the sheet
 * enqueues an [OperationRequest] into [OperationEngine], which executes it in
 * an application-scoped worker, mirrors it into a foreground-service
 * notification and persists it to disk so an interrupted batch can resume
 * after process death (guest package managers are idempotent — re-running
 * `install` for an already-installed set is a no-op).
 *
 * This file is the frozen contract between the engine ([OperationEngine]),
 * the executors ([OperationExecutor] implementations bind the guest calls),
 * the foreground service and every UI surface that observes operations.
 * Extend it only additively; never reshape existing fields.
 */

/** What a tracked operation does. Executors dispatch on this. */
enum class OperationKind { SOFTWARE_INSTALL, SOFTWARE_REMOVE, DESKTOP_INSTALL, DESKTOP_REMOVE }

/** Lifecycle of a [TrackedOperation]. */
enum class OperationPhase {
    /** Queued, waiting for the container's worker slot. */
    QUEUED,

    /** Executing right now (heartbeat fresh). */
    RUNNING,

    /** Executor reported success. */
    COMPLETED,

    /** Executor reported failure (non-zero exit). */
    FAILED,

    /** Cancelled by the user (or cancelled while queued). */
    CANCELLED,

    /** Stopped without a verdict — e.g. the environment vanished mid-run. */
    INTERRUPTED
}

/**
 * One queued unit of guest work. Fully serializable so the store can persist
 * it and any executor can re-materialize the run after a process restart.
 *
 * @param kind dispatch key for the executor registry
 * @param containerId environment (container) the batch belongs to
 * @param title human label shown in notifications and cards
 * @param payloadJson executor-specific spec, encoded by [OpPayloads]
 */
data class OperationRequest(
    val kind: OperationKind,
    val containerId: String,
    val title: String,
    val payloadJson: String
) {
    fun toJson(): String = JSONObject()
        .put("kind", kind.name)
        .put("containerId", containerId)
        .put("title", title)
        .put("payloadJson", payloadJson)
        .toString()

    companion object {
        fun fromJson(json: String): OperationRequest? = try {
            val obj = JSONObject(json)
            OperationRequest(
                kind = OperationKind.valueOf(obj.getString("kind")),
                containerId = obj.getString("containerId"),
                title = obj.getString("title"),
                payloadJson = obj.optString("payloadJson", "{}")
            )
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Live snapshot of one operation. `logTail` is the trailing slice of the
 * streamed guest output (in-memory only); the authoritative bounded copy
 * lives in the store file.
 */
data class TrackedOperation(
    val id: String,
    val request: OperationRequest,
    val phase: OperationPhase = OperationPhase.QUEUED,
    /** 0..1 estimate, or negative while the runner cannot estimate. */
    val progress: Float = -1f,
    /** Latest interesting guest line ("Setting up firefox …"). */
    val detail: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    /** Written periodically while RUNNING; used to detect stale entries. */
    val heartbeatAtMs: Long = System.currentTimeMillis(),
    /** 1 on the first attempt, +1 per resume/retry. */
    val attempt: Int = 1,
    val exitCode: Int? = null,
    /** Terminal result message ("" while active). */
    val message: String = "",
    val logTail: List<String> = emptyList()
) {
    val active: Boolean
        get() = phase == OperationPhase.QUEUED || phase == OperationPhase.RUNNING

    val finished: Boolean get() = !active

    /**
     * True when the operation stopped without succeeding and can be run
     * again — package-manager batches are idempotent, so a retry is always
     * safe (finished packages are skipped in seconds).
     */
    val resumable: Boolean
        get() = phase == OperationPhase.FAILED ||
            phase == OperationPhase.CANCELLED ||
            phase == OperationPhase.INTERRUPTED
}

/** Fresh operation id (UUID v4). */
fun newOperationId(): String = UUID.randomUUID().toString()

/**
 * One run handed to an [OperationExecutor]. `onLogLine` streams guest output
 * into the engine (log tail, progress parsing, persistence); `isCancelled`
 * flips true when the user cancelled — long runners should check it between
 * stages and treat a kill of their guest process as "exit cancelled".
 */
class OpContext(
    val onLogLine: (String) -> Unit,
    val isCancelled: () -> Boolean
)

/** Terminal outcome of one executed operation. */
data class OperationOutcome(
    val ok: Boolean,
    val exitCode: Int,
    val message: String
)

/**
 * Runs one [OperationRequest] inside the guest. Implementations wrap the
 * existing ops classes (SoftwareOps / DesktopOps) and must be safe to call
 * again after a cancelled run — the guest package managers are idempotent.
 */
interface OperationExecutor {
    val supportedKinds: Set<OperationKind>
    suspend fun execute(request: OperationRequest, context: OpContext): OperationOutcome
}

/**
 * Payload codec for [OperationRequest.payloadJson]. Software batches carry
 * catalog ids plus free-text package names; desktop ops carry a desktop id.
 * Plain JSON — safe to persist and re-parse after process death.
 */
object OpPayloads {

    /** Software-batch payload (install or remove — the kind decides). */
    fun software(catalogIds: List<String>, extraNames: List<String> = emptyList()): String =
        JSONObject()
            .put("catalogIds", JSONArray(catalogIds))
            .put("extraNames", JSONArray(extraNames))
            .toString()

    /** Desktop-batch payload (install or remove — the kind decides). */
    fun desktop(desktopId: String): String =
        JSONObject().put("desktopId", desktopId).toString()

    fun softwareCatalogIds(payloadJson: String): List<String> =
        stringList(payloadJson, "catalogIds")

    fun softwareExtraNames(payloadJson: String): List<String> =
        stringList(payloadJson, "extraNames")

    /** Desktop id, or null when the payload is malformed / not a desktop op. */
    fun desktopId(payloadJson: String): String? = try {
        JSONObject(payloadJson).optString("desktopId").takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    private fun stringList(payloadJson: String, key: String): List<String> = try {
        val array = JSONObject(payloadJson).optJSONArray(key) ?: return emptyList()
        List(array.length()) { i -> array.optString(i) }.filter { it.isNotBlank() }
    } catch (_: Exception) {
        emptyList()
    }
}
