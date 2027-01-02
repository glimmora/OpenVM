package com.openvm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Package-name table for the kebab "Desktop" manager ([DesktopOps]).
 *
 * Ground truth = the golden-image build pipeline (.github/workflows/
 * build-images.yml `install_desktop`): every per-pm package list below is
 * the same list CI uses to build the published desktop variants, so a
 * runtime install produces the same session the prebuilt images ship.
 *
 * `null` = this distro family does not package that desktop (the tile hides,
 * exactly like non-offered apps in [SoftwarePackageManager]).
 */
object DesktopPackageManager {

    /** Desktop ids the manager offers (app DE ids, not catalog forms). */
    val MANAGED_DESKTOPS: List<String> = listOf(
        "xfce4", "mate", "lxqt", "kde", "cinnamon", "lxde", "icewm", "i3", "openbox", "hyprland"
    )

    /** Session base deps installed alongside a desktop (never removed with it). */
    fun basePackagesFor(pmId: String): List<String>? = when (pmId) {
        "apt" -> listOf("dbus-x11", "xterm", "fonts-dejavu", "x11-xserver-utils")
        "apk" -> listOf("dbus-x11", "font-dejavu", "xterm")
        "pacman" -> listOf("dbus", "xterm", "ttf-dejavu")
        "dnf", "yum" -> listOf("dbus-x11", "xterm", "dejavu-sans-fonts")
        "zypper" -> listOf("dbus-1-x11", "glibc-locale", "dejavu-fonts")
        "xbps" -> listOf("dbus", "xterm", "dejavu-fonts-ttf")
        else -> null
    }

    /** Core session packages for [desktopId] on the given pm id, or null. */
    fun packagesFor(desktopId: String, pmId: String): List<String>? = when (desktopId) {
        "xfce4" -> when (pmId) {
            "dnf", "yum" -> listOf("xfce4-session", "xfce4-terminal")
            "zypper" -> listOf("xfce4-session", "xfconf", "xfwm4", "xfce4-panel", "xfce4-terminal")
            "apt", "apk", "pacman", "xbps" -> listOf("xfce4", "xfce4-terminal")
            else -> null
        }
        "mate" -> when (pmId) {
            "apt" -> listOf("mate", "mate-terminal")
            "apk" -> listOf("mate-session-manager", "mate-panel", "marco", "mate-terminal")
            else -> if (pmId in BINARY_PMS) listOf("mate-session-manager", "mate-terminal") else null
        }
        "lxqt" -> when (pmId) {
            "apt" -> listOf("lxqt-core", "qterminal")
            "apk" -> listOf("lxqt-desktop")
            "pacman" -> listOf("lxqt-desktop", "qterminal")
            "dnf", "yum" -> listOf("@lxqt-desktop")
            "zypper" -> listOf("lxqt-desktop")
            "xbps" -> listOf("lxqt")
            else -> null
        }
        "kde" -> when (pmId) {
            "apt" -> listOf("kde-plasma-desktop", "konsole")
            "apk" -> listOf("plasma-desktop", "plasma-workspace", "konsole")
            "pacman" -> listOf("plasma-desktop", "konsole")
            "dnf", "yum", "zypper" -> listOf("plasma-workspace", "konsole")
            "xbps" -> listOf("plasma-desktop", "plasma-workspace", "konsole")
            else -> null
        }
        "cinnamon" -> when (pmId) {
            "apt" -> listOf("cinnamon-core", "gnome-terminal")
            // Alpine: cinnamon-session is not packaged — same skip as the image CI.
            "apk" -> null
            "pacman" -> listOf("cinnamon", "gnome-terminal")
            "dnf", "yum" -> listOf("cinnamon", "cinnamon-session", "gnome-terminal")
            "zypper" -> listOf("cinnamon", "cinnamon-session")
            "xbps" -> listOf("cinnamon")
            else -> null
        }
        "lxde" -> when (pmId) {
            "apt" -> listOf("lxde-core")
            "apk" -> listOf("lxsession", "lxpanel", "pcmanfm", "lxterminal")
            "pacman" -> listOf("lxde")
            "dnf", "yum" -> listOf("@lxde-desktop")
            "zypper" -> listOf("patterns-openSUSE-lxde")
            "xbps" -> listOf("lxde")
            else -> null
        }
        "icewm" -> if (pmId in BINARY_PMS) listOf("icewm") else null
        "i3" -> when (pmId) {
            "apt" -> listOf("i3-wm", "i3status", "i3lock", "rxvt-unicode")
            else -> if (pmId in BINARY_PMS) listOf("i3", "i3status", "i3lock") else null
        }
        "openbox" -> when (pmId) {
            "apt" -> listOf("openbox", "obconf", "lxpanel")
            else -> if (pmId in BINARY_PMS) listOf("openbox") else null
        }
        "hyprland" -> when (pmId) {
            // Wayland stack — only packaged (and only meaningful) on Arch.
            "pacman" -> listOf("hyprland", "waybar", "foot", "wofi", "xorg-xwayland", "polkit")
            else -> null
        }
        else -> null
    }

    private val BINARY_PMS = setOf("apt", "dnf", "yum", "pacman", "apk", "zypper", "xbps")
}

/**
 * Kebab "Desktop > Change / Install / Remove" engine. Container desktops
 * live in two places:
 *  - [ContainerConfig.de] — the desktop the next session starts;
 *  - `desktop-<id>` entries in [ContainerConfig.software] — desktops the
 *    manager installed (so they can be re-used or removed later).
 *
 * Switching only rewrites the config: the next GUI launch sees the DE stamp
 * mismatch in GuiRootfsPrep and regenerates openvm-launch for the new DE.
 */
class DesktopOps(private val context: Context) {

    companion object {
        private const val TAG = "DesktopOps"

        /** Prefix of a desktop record inside ContainerConfig.software. */
        const val RECORD_PREFIX = "desktop-"

        private const val ACTION_INSTALL = "install"
        private const val ACTION_REMOVE = "remove"

        /** Record id for a managed desktop id. */
        fun recordIdFor(desktopId: String): String = RECORD_PREFIX + desktopId

        /** Desktop ids recorded as installed via the manager. */
        fun recordedDesktops(software: Collection<String>): Set<String> =
            software.filter { it.startsWith(RECORD_PREFIX) }
                .map { it.removePrefix(RECORD_PREFIX) }
                .toSet()

        /** True when [desktopId] is the container's active desktop. */
        fun isCurrent(container: ContainerConfig, desktopId: String): Boolean =
            DesktopDeConversion.normalizeDe(container.de) == DesktopDeConversion.normalizeDe(desktopId)
    }

    /** Install [desktopId]'s packages and make it the session desktop. */
    suspend fun install(
        containerId: String,
        desktopId: String,
        onLogLine: (String) -> Unit = {}
    ): SoftwareOperationResult = runDesktopBatch(ACTION_INSTALL, containerId, desktopId, onLogLine)

    /** Switch the session desktop to an installed [desktopId] (no packages). */
    suspend fun use(
        containerId: String,
        desktopId: String
    ): SoftwareOperationResult = withContext(Dispatchers.IO) {
        val manager = ContainerManager(context)
        val container = manager.getContainer(containerId)
            ?: return@withContext SoftwareOperationResult(false, -1, "Environment not found.")
        if (isCurrent(container, desktopId)) {
            return@withContext SoftwareOperationResult(false, -1, "That desktop is already active.")
        }
        if (desktopId !in recordedDesktops(container.software)) {
            return@withContext SoftwareOperationResult(
                false, -1, "Install that desktop first — it is not on this environment yet."
            )
        }
        updateConfig(manager, container, targetDe = desktopId)
        SoftwareOperationResult(true, 0, "${ContainerConfig.deLabel(desktopId)} is now the desktop — starts on the next launch.")
    }

    /** Remove [desktopId]'s packages (the active desktop must be switched away first). */
    suspend fun remove(
        containerId: String,
        desktopId: String,
        onLogLine: (String) -> Unit = {}
    ): SoftwareOperationResult = runDesktopBatch(ACTION_REMOVE, containerId, desktopId, onLogLine)

    private suspend fun runDesktopBatch(
        action: String,
        containerId: String,
        desktopId: String,
        onLogLine: (String) -> Unit
    ): SoftwareOperationResult = withContext(Dispatchers.IO) {
        val manager = ContainerManager(context)
        val container = manager.getContainer(containerId)
            ?: return@withContext SoftwareOperationResult(false, -1, "Environment not found — it may have been deleted.")
        if (action == ACTION_REMOVE && isCurrent(container, desktopId)) {
            return@withContext SoftwareOperationResult(
                false, -1, "Switch to another desktop first — this one is active."
            )
        }
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        if (!rootfs.isDirectory) {
            return@withContext SoftwareOperationResult(false, -1, "The root filesystem for this environment is missing.")
        }
        val pm = PackageManagerRegistry.forRootfsWithFallback(rootfs)
            ?: return@withContext SoftwareOperationResult(false, -1, "This distro has no supported package manager.")
        val core = DesktopPackageManager.packagesFor(desktopId, pm.id)
            ?: return@withContext SoftwareOperationResult(
                false, -1, "${ContainerConfig.deLabel(desktopId)} is not packaged for this distro."
            )
        val neededCmd = if (action == ACTION_INSTALL) pm.installCmd else pm.removeCmd
        if (neededCmd == null) {
            return@withContext SoftwareOperationResult(
                false, -1, "This distro's package manager cannot $action desktops automatically."
            )
        }
        val label = ContainerConfig.deLabel(desktopId)
        val command = if (action == ACTION_INSTALL) {
            val base = DesktopPackageManager.basePackagesFor(pm.id).orEmpty()
            SoftwarePackageManager.buildInstallCommand(pm, base + core)
        } else {
            SoftwarePackageManager.buildRemoveCommand(pm, core)
        } ?: return@withContext SoftwareOperationResult(false, -1, "Nothing to $action.")

        onLogLine("$ ${command.take(240)}")
        val exitCode = try {
            val runner = ProotRunner(context, onLogLine, ProotBinary.Purpose.SETUP)
            runner.executeCommand(
                rootfs.absolutePath,
                command,
                extraEnv = SoftwarePackageManager.guestEnvFor(pm.id)
            )
        } catch (t: Throwable) {
            onLogLine("! guest exec failed: ${t.message}")
            Log.e(TAG, "runDesktopBatch($action) failed", t)
            -1
        }

        withContext(NonCancellable) {
            if (exitCode == 0) {
                if (action == ACTION_INSTALL) {
                    updateConfig(manager, container, targetDe = desktopId, alsoRecord = desktopId)
                    onLogLine("✓ Installed $label and made it the desktop (next launch uses it).")
                } else {
                    val updatedSoftware = container.software - recordIdFor(desktopId)
                    if (updatedSoftware != container.software) {
                        manager.updateContainer(container.copy(software = updatedSoftware))
                    }
                    onLogLine("✓ Removed $label packages (shared libraries are kept).")
                }
                SoftwareOperationResult(true, 0, "Desktop $action completed.")
            } else {
                SoftwareOperationResult(
                    false, exitCode,
                    "Package manager exited with code $exitCode — check the log above."
                )
            }
        }
    }

    /**
     * Persist a desktop switch: the desktop we are LEAVING is recorded as
     * installed (its packages are still on disk), the target becomes
     * [ContainerConfig.de] and optionally joins the installed records.
     */
    private fun updateConfig(
        manager: ContainerManager,
        container: ContainerConfig,
        targetDe: String,
        alsoRecord: String? = null
    ) {
        val software = container.software.toMutableSet()
        val oldDe = DesktopDeConversion.normalizeDe(container.de)
        if (oldDe.isNotBlank() && oldDe != "none") {
            software += recordIdFor(oldDe)
        }
        alsoRecord?.let { software += recordIdFor(it) }
        manager.updateContainer(
            container.copy(
                de = targetDe,
                wm = "none",
                software = software.toList()
            )
        )
    }
}
