package com.openvm

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SessionTerminateReceiver
 *
 * A static BroadcastReceiver that handles the "Terminate Session" action.
 * This is designed to be called from a notification action button or explicitly.
 * It performs an aggressive cleanup of all Linux-related processes and temporary files.
 *
 * Threading contract (audit I-05):
 *  - [onReceive] runs on the main thread; it must never block there. The heavy
 *    part (pkill subprocesses, process kills, disk deletes) is dispatched to a
 *    single-thread worker and the broadcast result is kept alive via [goAsync]
 *    until that work finishes.
 *  - When MainActivity is alive it ALSO terminates the session
 *    (its dynamic receiver → terminateSession → performCleanup). The
 *    [CLEANUP_IN_FLIGHT] guard makes the heavy part idempotent: concurrent or
 *    repeated invocations (notification + in-app Stop racing) run it exactly once
 *    and any duplicate returns immediately — safe if the receiver is invoked again.
 *  - The cheap state steps (lifecycle gate, FGS stop, notification cancel) are
 *    always executed synchronously so sticky-restart protection is immediate.
 */
class SessionTerminateReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SessionTerminateReceiver"

        /** Single-thread worker so cleanup subprocess/disk work never blocks the main thread. */
        private val cleanupExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "openvm-session-terminate").apply { isDaemon = true }
        }

        /** True while the heavy cleanup part is already running (idempotence guard). */
        private val CLEANUP_IN_FLIGHT = AtomicBoolean(false)

        /** Hard cap per pkill so a stuck subprocess can never wedge the worker. */
        private const val PKILL_TIMEOUT_MS = 1_500L

        /**
         * Guest + display process name patterns killed by [performCleanup]
         * (`pkill -9 -f <pattern>`). Both guest runtimes must be covered:
         * classic PRoot (`libproot.so` — matches "proot") and the systrap
         * tawcroot launcher (`libtawcroot.so` — its cmdline contains no
         * "proot", so it needs its own pattern or its guests survive
         * Terminate as zombies).
         */
        internal fun sessionTerminateKillPatterns(): List<String> =
            listOf("proot", "tawcroot", "Xvnc", "websockify", "Xwayland", "pulseaudio")

        /**
         * Perform aggressive cleanup of all Linux-related processes.
         * This can be called from within the app or from the broadcast receiver.
         *
         * @param onHeavyComplete invoked once the heavy part has run (or was deduped
         *   because another cleanup was already in flight). The broadcast receiver
         *   uses it to finish its [goAsync] PendingResult; callers that don't care
         *   may omit it.
         */
        fun performCleanup(context: Context, onHeavyComplete: (() -> Unit)? = null) {
            Log.i(TAG, "Starting aggressive session cleanup...")

            // 0. Mark intentional stop + deny FGS first so death monitors do not
            // treat pkill -9 / SIGKILL (exit 137) as Android OOM, and sticky
            // restarts cannot repost notifications. Cheap + idempotent: always sync.
            try {
                SessionLifecycleGate.setUserStopInProgress(context, true)
                SessionLifecycleGate.setAllowed(context, false)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear session FGS gate / user-stop flag: ${e.message}")
            }

            // 1. Stop keep-alive / display FGS and clear the single session notification
            // (cheap async service intents — safe on any thread).
            try {
                SessionKeepAliveService.stop(context)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop SessionKeepAliveService: ${e.message}")
            }
            try {
                X11Service.stop(context)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop X11Service: ${e.message}")
            }
            cancelSessionNotifications(context)

            // 5. Clear active container state early (cheap pref write, idempotent)
            // so a deduped second call cannot resurrect it after the first finished.
            try {
                val prefs = context.getSharedPreferences("openvm_state", Context.MODE_PRIVATE)
                prefs.edit().remove("active_container_id").apply()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear active container state: ${e.message}")
            }

            // 2-4. Heavy part: process kills + disk deletes. Run at most once
            // concurrently; if a cleanup is already in flight, finish immediately —
            // the running one performs the same work.
            if (CLEANUP_IN_FLIGHT.compareAndSet(false, true)) {
                val appCtx = context.applicationContext
                try {
                    cleanupExecutor.execute {
                        try {
                            performHeavyCleanup(appCtx)
                        } catch (t: Throwable) {
                            Log.e(TAG, "Heavy cleanup failed", t)
                        } finally {
                            CLEANUP_IN_FLIGHT.set(false)
                            try {
                                onHeavyComplete?.invoke()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (t: Throwable) {
                    // Executor rejected the task — never leave the guard wedged.
                    CLEANUP_IN_FLIGHT.set(false)
                    Log.e(TAG, "Failed to dispatch heavy cleanup", t)
                    try {
                        onHeavyComplete?.invoke()
                    } catch (_: Exception) {
                    }
                }
            } else {
                Log.i(TAG, "Cleanup already in flight — skipping duplicate (idempotent)")
                try {
                    onHeavyComplete?.invoke()
                } catch (_: Exception) {
                }
            }
        }

        /**
         * Blocking heavy cleanup — worker thread only:
         * pkill subprocesses, :x11/:wayland process kills, temp file deletion,
         * final notification cancel (in case a sticky restart raced the kills).
         */
        private fun performHeavyCleanup(context: Context) {
            // 2. Kill background processes by name using pkill (bounded wait)
            val processesToKill = sessionTerminateKillPatterns()
            processesToKill.forEach { name ->
                try {
                    Log.d(TAG, "Killing process: $name")
                    val process = Runtime.getRuntime().exec(arrayOf("pkill", "-9", "-f", name))
                    if (!process.waitFor(PKILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        Log.w(TAG, "pkill $name timed out — destroying")
                        process.destroyForcibly()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to kill $name: ${e.message}")
                }
            }

            // 3. Explicitly kill the :x11 and :wayland service/activity processes
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val packageName = context.packageName
                val x11ProcessName = "$packageName:x11"
                val waylandProcessName = "$packageName:wayland"

                am.runningAppProcesses?.forEach { processInfo ->
                    if (processInfo.processName == x11ProcessName || processInfo.processName == waylandProcessName) {
                        Log.i(TAG, "Found process ${processInfo.processName} (PID: ${processInfo.pid}), killing it...")
                        android.os.Process.killProcess(processInfo.pid)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to kill :x11 or :wayland process: ${e.message}")
            }

            // 4. Clear temporary files and locks
            try {
                // Clear host-side tmp directories
                val cacheDir = context.cacheDir
                cacheDir.listFiles()?.forEach { file ->
                    if (file.isDirectory && (file.name.contains("_tmp") || file.name == "shm" || file.name == ".X11-unix")) {
                        Log.d(TAG, "Cleaning temp directory: ${file.name}")
                        deleteRecursive(file)
                    }
                    if (file.name == "x11_server.log") {
                        file.delete()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear temp files: ${e.message}")
            }

            // 6. Final notification cancel (after kills, in case a sticky restart raced)
            SessionLifecycleGate.setAllowed(context, false)
            cancelSessionNotifications(context)

            Log.i(TAG, "Cleanup finished.")
        }

        private fun cancelSessionNotifications(context: Context) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                nm.cancel(SessionNotificationManager.NOTIFICATION_ID)
                nm.cancel(405) // legacy X11-only notification id (pre-unify)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear notification: ${e.message}")
            }
        }

        private fun deleteRecursive(fileOrDirectory: File) {
            if (fileOrDirectory.isDirectory) {
                fileOrDirectory.listFiles()?.forEach { deleteRecursive(it) }
            }
            fileOrDirectory.delete()
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == MainActivity.ACTION_TERMINATE_SESSION) {
            Log.i(TAG, "Received ACTION_TERMINATE_SESSION broadcast")

            // Keep the process at broadcast priority while the async cleanup runs,
            // and release it as soon as the worker is done.
            val pending = goAsync()
            performCleanup(context, onHeavyComplete = {
                try {
                    pending.finish()
                } catch (_: Exception) {
                }
            })

            // If MainActivity is running, it should also handle the UI reset.
            // We don't need to do anything else here as MainActivity also listens for this broadcast.
            // But just in case MainActivity is NOT running, our cleanup ensures the processes are gone.
        }
    }
}
