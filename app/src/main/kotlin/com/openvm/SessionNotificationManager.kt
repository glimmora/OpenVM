package com.openvm

import android.app.ActivityManager
import android.content.Context
import java.io.File

/**
 * Publishes the "session is running" notification via [SessionKeepAliveService]
 * so the process keeps elevated priority while the app is backgrounded.
 *
 * The notification reflects what is really live for the active container:
 * title "OpenVM session active", content "<env> · desktop only / terminal(s)".
 * Desktop evidence comes from the `:x11` / `:wayland` process list (never
 * `pgrep -f :x11` — see [isAppProcessSuffixProbe]); terminal shells are the
 * remaining guest launcher processes (libproot.so / libtawcroot.so).
 */
class SessionNotificationManager(
    private val context: Context,
    private val containerManager: ContainerManager
) {
    companion object {
        const val NOTIFICATION_ID = 404
        const val CHANNEL_ID = "openvm_session_channel"
        const val ACTION_TERMINATE_SESSION = "com.openvm.ACTION_TERMINATE_SESSION"

        /** Notification title used for every live session. */
        const val NOTIFICATION_TITLE = "OpenVM session active"
    }

    fun createNotificationChannel() {
        // Ensure channel exists before any startForegroundService call (Crash D).
        SessionKeepAliveService.ensureChannel(context)
    }

    fun updateSessionNotification(
        containerId: String,
        ramUsedMB: Int,
        isPollingStats: Boolean,
        activeContainerId: String?
    ) {
        // Only while this container is the active session — never from poller after Stop.
        if (activeContainerId == null || activeContainerId != containerId) {
            return
        }

        val container = containerManager.getContainer(containerId)
        val name = container?.name ?: "Linux Session"

        val distroIcon = when (container?.distro) {
            "debian" -> R.drawable.ic_debian
            "ubuntu" -> R.drawable.ic_ubuntu
            "kali" -> R.drawable.ic_kali
            "archlinux" -> R.drawable.ic_archlinux
            else -> R.drawable.ic_alpine
        }

        val desktopActive = isDesktopSessionActive()
        val terminalCount = liveTerminalShellCount(
            guestLauncherCount = countGuestLauncherProcesses(
                containerManager.getContainerRootfsPath(containerId)
            ),
            desktopActive = desktopActive
        )
        val contentText = sessionNotificationText(
            envName = name,
            desktopActive = desktopActive,
            terminalCount = terminalCount
        )

        SessionKeepAliveService.update(
            context = context,
            containerId = containerId,
            title = NOTIFICATION_TITLE,
            text = contentText,
            iconRes = distroIcon
        )
    }

    fun clearSessionNotification() {
        SessionLifecycleGate.setAllowed(context, false)
        SessionKeepAliveService.stop(context)
        X11Service.stop(context)
        try {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ID)
            nm?.cancel(405)
        } catch (_: Exception) {
        }
    }

    /** Desktop evidence: the app's own `:x11` / `:wayland` display server processes. */
    private fun isDesktopSessionActive(): Boolean {
        if (isAppProcessSuffixRunning(":x11")) return true
        if (isAppProcessSuffixRunning(":wayland")) return true
        return false
    }

    /** Same probe as [MainActivity.isAppProcessSuffixRunning] — ActivityManager only. */
    private fun isAppProcessSuffixRunning(suffix: String): Boolean {
        return try {
            val am = context.applicationContext
                .getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val target = context.packageName + suffix
            am.runningAppProcesses?.any { it.processName == target } == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * One host launcher process per guest instance (a terminal shell, or the
     * desktop session's single guest) whose cmdline targets [rootfsPath].
     * Mirrors the /proc cmdline scan already used by [MainActivity.isProcessRunning]
     * as fallback — no `pgrep` child processes here because the stats poller
     * calls this every few seconds. Scoping by the active container's rootfs
     * keeps install-time proot churn of other containers out of the count.
     */
    private fun countGuestLauncherProcesses(rootfsPath: String): Int {
        var count = 0
        val files = try {
            File("/proc").listFiles() ?: return 0
        } catch (_: Exception) {
            return 0
        }
        for (file in files) {
            if (!file.name.all { it.isDigit() }) continue
            val cmdline = try {
                File(file, "cmdline").readText()
            } catch (_: Exception) {
                continue
            }
            if ((cmdline.contains("libproot.so") || cmdline.contains("libtawcroot.so")) &&
                cmdline.contains(rootfsPath)
            ) {
                count++
            }
        }
        return count
    }
}
