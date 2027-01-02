package com.openvm.ops

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.openvm.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that mirrors [OperationEngine.operations] into the status
 * bar while tracked background operations run.
 *
 * While any operation is QUEUED or RUNNING it keeps a silent ongoing
 * notification with the live progress of the first running batch (falling
 * back to the newest queued one) and a "Cancel" action that cancels that
 * batch straight from the shade, and holds a PARTIAL wake lock + WifiLock so
 * guest package-manager batches do not stall with the screen off.
 *
 * Terminal verdicts surface as one auto-cancel alert per operation on a
 * separate channel — visible even when the app is backgrounded. CANCELLED
 * and INTERRUPTED never alert (the user cancelled; the app surfaces the
 * resume card). Retrying a finished operation clears its stale alert.
 *
 * The service is START_STICKY: after process death the system restarts it
 * with a null intent, the engine re-materializes its store and auto-resumes
 * interrupted batches, and this service re-collects the state flow. It stops
 * itself (releasing both locks) a few seconds after the last operation goes
 * idle, so nothing is held while no batch runs.
 */
class OperationForegroundService : Service() {

    companion object {
        private const val TAG = "OpsForegroundService"

        /** Silent ongoing progress of the running batch (IMPORTANCE_LOW). */
        const val CHANNEL_PROGRESS = "openvm_ops_progress"

        /** Completion / failure alerts for finished batches (IMPORTANCE_DEFAULT). */
        const val CHANNEL_ALERTS = "openvm_ops_alerts"

        /** Ongoing progress notification id (the foreground-service notification). */
        const val NOTIF_PROGRESS_ID = 2101

        /** Notification action: cancel the currently RUNNING operation. */
        const val ACTION_CANCEL_CURRENT_OP = "com.openvm.action.CANCEL_CURRENT_OP"

        /** Wake/Wi-Fi lock lease; renewed by re-acquire while operations stay active. */
        private const val LOCK_LEASE_MS = 60L * 60 * 1000

        /** Grace period after the last active operation before the service stops itself. */
        private const val IDLE_STOP_GRACE_MS = 3000L

        /** Ongoing notification refresh cap (~1/s) so SystemUI stays healthy. */
        private const val PROGRESS_THROTTLE_MS = 1000L

        /**
         * Create both operation channels. Idempotent; safe (and required) to
         * call before any startForegroundService on strict OEMs.
         */
        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            try {
                val nm = context.applicationContext
                    .getSystemService(NotificationManager::class.java) ?: return
                if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_PROGRESS,
                            "Background Operations",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply {
                            description =
                                "Live progress of software and desktop operations running in the background"
                            setShowBadge(false)
                            setSound(null, null)
                            enableVibration(false)
                        }
                    )
                }
                if (nm.getNotificationChannel(CHANNEL_ALERTS) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ALERTS,
                            "Operation Results",
                            NotificationManager.IMPORTANCE_DEFAULT
                        ).apply {
                            description =
                                "Completion and failure alerts for background operations"
                            setShowBadge(false)
                        }
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "ensureChannel failed: ${e.message}")
            }
        }
    }

    // ── Instance state ───────────────────────────────────────────────────────────

    /** Service-scoped; everything the collector does is cancelled in [onDestroy]. */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Last phase seen per operation id — drives transition alerts and retry cleanup. */
    private val lastPhases = HashMap<String, OperationPhase>()

    /** Pending idle shutdown; cancelled whenever an operation becomes active again. */
    private var idleStopJob: Job? = null

    /** ElapsedRealtime of the last ongoing-notification post (~1/s throttle). */
    private var lastProgressPostMs = 0L

    /** Id of the operation the ongoing notification currently shows. */
    private var shownOpId: String? = null

    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var wifiLock: WifiManager.WifiLock? = null

    /** True between [acquireLocks] and [releaseLocks]. */
    @Volatile private var locksHeld = false

    /** Set in [onDestroy] — the collector must not (re)acquire locks afterwards. */
    @Volatile private var shutdown = false

    /** Serializes lock acquire/release between the collector thread and [onDestroy]. */
    private val lockGuard = Any()

    // ────────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ────────────────────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        // FGS contract first: channel + immediate promote before any other work
        // (Android 12+ kills a startForegroundService that never promotes within
        // seconds). This also covers every onStartCommand path, including
        // null-intent sticky restarts.
        ensureChannel(this)
        try {
            startForeground(NOTIF_PROGRESS_ID, buildPlaceholderNotification())
        } catch (e: Exception) {
            Log.e(TAG, "onCreate startForeground failed", e)
        }
        // Single collector coroutine — all mutable state below is confined to it.
        // StateFlow replays the current list immediately, so a service started
        // mid-run (or sticky-restarted) picks the live batches up at once.
        serviceScope.launch {
            OperationEngine.operations.collect { ops ->
                try {
                    handleOperations(ops)
                } catch (e: Exception) {
                    // One bad emission must not kill the collector — the service
                    // would zombie with its locks held until the process dies.
                    Log.e(TAG, "Failed to process operations emission", e)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_CURRENT_OP) {
            val running = OperationEngine.operations.value
                .firstOrNull { it.phase == OperationPhase.RUNNING }
            if (running != null) {
                OperationEngine.cancel(running.id)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        shutdown = true
        serviceScope.cancel()
        releaseLocks()
        // Let the controller start us again on the next enqueue/retry.
        OperationServiceController.onServiceStopped()
        super.onDestroy()
    }

    // ────────────────────────────────────────────────────────────────────────────
    // State-flow handling (collector thread only, except the lock helpers)
    // ────────────────────────────────────────────────────────────────────────────

    private fun handleOperations(ops: List<TrackedOperation>) {
        processPhaseTransitions(ops)

        val activeOps = ops.filter { it.active }
        if (activeOps.isNotEmpty()) {
            idleStopJob?.cancel()
            idleStopJob = null
            acquireLocks()
            publishProgressThrottled(activeOps)
        } else {
            releaseLocks()
            // Next active period force-posts immediately (no throttle carry-over).
            shownOpId = null
            lastProgressPostMs = 0L
            scheduleIdleStop()
        }
    }

    /** Post per-operation alerts and clear stale ones, tracking phase transitions. */
    private fun processPhaseTransitions(ops: List<TrackedOperation>) {
        val liveIds = HashSet<String>(ops.size)
        for (op in ops) {
            liveIds.add(op.id)
            val previous = lastPhases[op.id]
            if (previous == null) {
                // First sighting. An op that is already terminal predates this
                // service instance (persisted verdict) — never re-alert it.
                lastPhases[op.id] = op.phase
                continue
            }
            if (previous == op.phase) continue
            when {
                op.phase == OperationPhase.COMPLETED && previous.isActivePhase() ->
                    postAlert(op, success = true)
                op.phase == OperationPhase.FAILED && previous.isActivePhase() ->
                    postAlert(op, success = false)
                // CANCELLED / INTERRUPTED never alert. A terminal op that goes
                // active again was retried from the app — drop its stale alert.
                op.phase.isActivePhase() && previous.isFinishedPhase() ->
                    cancelStaleAlert(op.id)
            }
            lastPhases[op.id] = op.phase
        }
        // Mirror the engine's bounded history so the map cannot grow forever.
        lastPhases.keys.retainAll(liveIds)
    }

    /** Update the ongoing notification at most ~once per second (SystemUI health). */
    private fun publishProgressThrottled(activeOps: List<TrackedOperation>) {
        // Newest-first list: show the first RUNNING batch, else the newest QUEUED.
        val shown = activeOps.firstOrNull { it.phase == OperationPhase.RUNNING }
            ?: activeOps.first()
        val queuedBehind = activeOps.size - 1
        val now = SystemClock.elapsedRealtime()
        if (shown.id == shownOpId && now - lastProgressPostMs < PROGRESS_THROTTLE_MS) return
        shownOpId = shown.id
        lastProgressPostMs = now
        publishProgressNow(shown, queuedBehind)
    }

    /**
     * Stop a few seconds after the last active operation. The delay absorbs
     * queue churn (a retry landing right after a completion), and the in-flight
     * job is cancelled whenever an op becomes active again — no double stops.
     */
    private fun scheduleIdleStop() {
        if (idleStopJob?.isActive == true) return
        idleStopJob = serviceScope.launch {
            delay(IDLE_STOP_GRACE_MS)
            // Re-check: the collector may not have run the emission that arrived
            // during the grace window yet — never stop on a race.
            if (OperationEngine.operations.value.any { it.active }) return@launch
            OperationServiceController.onServiceStopped()
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (e: Exception) {
                Log.w(TAG, "stopForeground failed: ${e.message}")
            }
            stopSelf()
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // Notifications
    // ────────────────────────────────────────────────────────────────────────────

    /** Placeholder shown between service start and the first collector emission. */
    private fun buildPlaceholderNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OpenVM — background operations")
            .setContentText("Preparing background operations…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun buildProgressNotification(op: TrackedOperation, queuedBehind: Int): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OpenVM — background operations")
            .setContentText(op.request.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(op.detail.ifBlank { "Waiting…" }))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(mainActivityPendingIntent())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                cancelCurrentOpPendingIntent()
            )
        if (op.progress >= 0f) {
            builder.setProgress(100, (op.progress * 100).toInt().coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        if (queuedBehind > 0) {
            builder.setSubText("+$queuedBehind queued")
        }
        return builder.build()
    }

    /** Immediate SystemUI publish of the ongoing notification (FGS promote refresh). */
    private fun publishProgressNow(op: TrackedOperation, queuedBehind: Int) {
        val notif = buildProgressNotification(op, queuedBehind)
        try {
            startForeground(NOTIF_PROGRESS_ID, notif)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update progress notification", e)
            try {
                NotificationManagerCompat.from(this).notify(NOTIF_PROGRESS_ID, notif)
            } catch (e2: Exception) {
                Log.e(TAG, "Failed to notify progress", e2)
            }
        }
    }

    /** One auto-cancel completion/failure alert; id is a stable hash of the op id. */
    private fun postAlert(op: TrackedOperation, success: Boolean) {
        val title = (if (success) "✓ " else "! ") + op.request.title
        val text = if (success) {
            op.message.ifBlank { "Completed." }
        } else {
            op.message.ifBlank { "Failed — open OpenVM to retry." }
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(
                if (success) {
                    android.R.drawable.stat_sys_download_done
                } else {
                    android.R.drawable.stat_notify_error
                }
            )
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(mainActivityPendingIntent())
            .build()
        try {
            val nm = NotificationManagerCompat.from(this)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                nm.areNotificationsEnabled()
            ) {
                nm.notify(alertId(op.id), notif)
            }
        } catch (e: Exception) {
            // POST_NOTIFICATIONS may be denied — alerts just don't show, never crash.
            Log.w(TAG, "Failed to post operation alert: ${e.message}")
        }
    }

    /** Best-effort removal of a retrying operation's stale failure/completion alert. */
    private fun cancelStaleAlert(opId: String) {
        try {
            NotificationManagerCompat.from(this).cancel(alertId(opId))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel stale alert: ${e.message}")
        }
    }

    /** Stable positive notification id for one operation (retry re-posts under it). */
    private fun alertId(opId: String): Int {
        val hash = opId.hashCode()
        return when {
            hash >= 0 -> hash
            hash == Int.MIN_VALUE -> 1
            else -> -hash
        }
    }

    /** Intent that opens MainActivity and brings it to front. */
    private fun mainActivityPendingIntent(): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** "Cancel" action on the ongoing notification — cancels the RUNNING batch. */
    private fun cancelCurrentOpPendingIntent(): PendingIntent {
        val intent = Intent(this, OperationForegroundService::class.java)
            .setAction(ACTION_CANCEL_CURRENT_OP)
        return PendingIntent.getService(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    // ────────────────────────────────────────────────────────────────────────────
    // Wake / Wi-Fi locks
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * Hold a PARTIAL wake lock + WifiLock while operations are active. Acquire
     * is idempotent (flag-guarded); a wake lock whose lease expired mid-run is
     * re-acquired (renewed) on the next emission. SecurityException-tolerant —
     * a missing lock degrades battery behaviour, it must never crash the op.
     */
    private fun acquireLocks() {
        synchronized(lockGuard) {
            if (shutdown) return
            if (locksHeld) {
                // Renewal: the lease may have lapsed mid-run while operations
                // are still active — take the wake lock again (idempotent).
                renewWakeLock()
                return
            }
            locksHeld = true
            try {
                val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = powerManager
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "openvm:ops")
                    .apply {
                        setReferenceCounted(false)
                        acquire(LOCK_LEASE_MS)
                    }
            } catch (e: Exception) {
                Log.w(TAG, "WakeLock acquire failed: ${e.message}")
            }
            try {
                val wifiManager = applicationContext
                    .getSystemService(Context.WIFI_SERVICE) as WifiManager
                wifiLock = wifiManager
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "openvm:ops:wifi")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            } catch (e: Exception) {
                Log.w(TAG, "WifiLock acquire failed: ${e.message}")
            }
        }
    }

    /** Re-take the wake lock if its lease timed out while operations still run. */
    private fun renewWakeLock() {
        val lock = wakeLock ?: return
        try {
            if (!lock.isHeld) {
                lock.acquire(LOCK_LEASE_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock renew failed: ${e.message}")
        }
    }

    /** Release both locks when no operation is active. Null-safe and idempotent. */
    private fun releaseLocks() {
        synchronized(lockGuard) {
            if (!locksHeld) return
            locksHeld = false
            try {
                wakeLock?.let { if (it.isHeld) it.release() }
            } catch (e: Exception) {
                Log.w(TAG, "WakeLock release failed: ${e.message}")
            }
            try {
                wifiLock?.let { if (it.isHeld) it.release() }
            } catch (e: Exception) {
                Log.w(TAG, "WifiLock release failed: ${e.message}")
            }
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // Phase helpers
    // ────────────────────────────────────────────────────────────────────────────

    private fun OperationPhase.isActivePhase(): Boolean =
        this == OperationPhase.QUEUED || this == OperationPhase.RUNNING

    private fun OperationPhase.isFinishedPhase(): Boolean = !isActivePhase()
}
