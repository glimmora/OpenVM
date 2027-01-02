package com.openvm

import android.content.Context
import android.util.Log
import com.openvm.ui.components.SoftwareCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections

/** Which mode the per-container software manager sheet opens in (card kebab). */
enum class SoftwareManagerMode { INSTALL, REMOVE }

/** Final outcome of one batch install / remove run. */
data class SoftwareOperationResult(
    val ok: Boolean,
    val exitCode: Int,
    val message: String
)

/**
 * Best-effort translation of [SoftwareCatalog] ids onto real guest package
 * names per package-manager family. A `null` result means "not offered on
 * this distro" — the UI hides the tile, and wrong guesses must fail
 * gracefully at install time (the pm prints an error and the run stops).
 *
 * Only binary package managers are mapped (apt / dnf / yum / pacman / apk /
 * zypper / xbps). Source-based and minimal distros (gentoo, nix, guix,
 * slackware, openwrt) have no safe one-shot batch mapping — their sheets
 * fall back to the explanation card, mirroring [PackageManagerRegistry].
 */
object SoftwarePackageManager {

    /** npm package installed for the OpenCode catalog id ([SoftwareOps] wires the global install). */
    const val OPENCODE_NPM_PACKAGE = "opencode-ai"

    /** Name shared by every supported pm for this catalog app, or null. */
    private fun common(name: String, pmId: String): String? =
        if (pmId in BINARY_PMS) name else null

    private val BINARY_PMS = setOf("apt", "dnf", "yum", "pacman", "apk", "zypper", "xbps")

    /** Every catalog id — distinguishes "app not offered" from raw package names. */
    private val CATALOG_IDS: Set<String> by lazy {
        SoftwareCatalog.defaultCatalogue().map { it.id }.toSet()
    }

    /**
     * Real guest package name for a [SoftwareCatalog] id on the given pm id,
     * or null when the app is not offered on that distro.
     * Follows [PackageManagerRegistry.firefoxPkg]'s per-pm pattern.
     */
    fun packageNameFor(catalogId: String, pmId: String): String? = when (catalogId) {
        "chromium" -> common("chromium", pmId)
        "firefox" -> when (pmId) {
            "apt", "pacman", "dnf", "yum", "apk", "xbps" -> "firefox"
            "zypper" -> "MozillaFirefox" // openSUSE
            else -> null
        }
        "vlc" -> common("vlc", pmId) // dnf/yum need RPM Fusion — best effort, fails at install
        "mpv" -> common("mpv", pmId)
        "code-oss" -> when (pmId) {
            "pacman" -> "code" // Arch [extra] ships the OSS build
            "apk" -> "code-oss" // Alpine community
            // apt ("code" lives only in Microsoft's third-party repo), dnf/yum (COPR),
            // zypper (OBS) and xbps need extra repos — not offered by default.
            else -> null
        }
        "geany" -> common("geany", pmId)
        "thunar" -> common("thunar", pmId)
        "pcmanfm" -> common("pcmanfm", pmId)
        "dolphin" -> common("dolphin", pmId)
        "ranger" -> common("ranger", pmId)
        "nnn" -> common("nnn", pmId)
        "neovim" -> common("neovim", pmId)
        "gimp" -> common("gimp", pmId)
        "inkscape" -> common("inkscape", pmId)
        // Developer tools. pacman (nodejs) and xbps (nodejs) bundle npm, so
        // the npm tile hides there; "opencode" is installed through npm in
        // [SoftwareOps] and resolves to the npm/nodejs package here.
        "nodejs" -> common("nodejs", pmId)
        "npm" -> when (pmId) {
            "apt", "dnf", "yum", "apk", "zypper" -> "npm"
            else -> null
        }
        "python3" -> when (pmId) {
            "pacman" -> "python" // Arch calls it python
            else -> common("python3", pmId)
        }
        "pip" -> when (pmId) {
            "apt", "dnf", "yum", "zypper", "xbps" -> "python3-pip"
            "pacman" -> "python-pip"
            "apk" -> "py3-pip"
            else -> null
        }
        "git" -> common("git", pmId)
        "buildtools" -> when (pmId) {
            "apt" -> "build-essential"
            "pacman", "xbps" -> "base-devel"
            "dnf", "yum" -> "@development-tools"
            "apk" -> "build-base"
            "zypper" -> "patterns-devel_basis"
            else -> null
        }
        "gh" -> when (pmId) {
            "pacman", "xbps", "apk" -> "github-cli"
            "dnf", "yum", "zypper" -> "gh"
            else -> null // apt: lives only in the cli.github.com repo
        }
        "htop" -> common("htop", pmId)
        "tmux" -> common("tmux", pmId)
        "jq" -> common("jq", pmId)
        "curl" -> common("curl", pmId)
        "wget" -> common("wget", pmId)
        // OpenSSH server: the guest package name differs per family, and the
        // port/service setup is wired by [SoftwareOps] via [GuestServices].
        "sshd" -> when (pmId) {
            "apt", "dnf", "yum" -> "openssh-server"
            "pacman", "apk", "zypper", "xbps" -> "openssh"
            else -> null
        }
        else -> null
    }

    /**
     * Resolve a stored software id (catalog id OR a raw package name recorded
     * from a earlier free-text install) to the guest package on [pmId].
     * Catalog ids that are not offered return null; raw names pass through.
     */
    fun resolveSoftwareId(softwareId: String, pmId: String): String? {
        val pkg = packageNameFor(softwareId, pmId)
        if (pkg != null) return pkg
        return if (softwareId in CATALOG_IDS) null else softwareId
    }

    /** True when [name] is a plausible single pm package name (no whitespace). */
    fun isPlausiblePackageName(name: String): Boolean {
        val n = name.trim()
        return n.isNotEmpty() && n.none { it.isWhitespace() }
    }

    /**
     * One-shot install command for the whole batch, or null when [pm] cannot
     * install (installCmd null) or nothing plausible remains after filtering.
     */
    fun buildInstallCommand(pm: PmInfo, packages: List<String>): String? =
        buildCommand(pm.installCmd, packages)

    /** Remove-command counterpart of [buildInstallCommand]. */
    fun buildRemoveCommand(pm: PmInfo, packages: List<String>): String? =
        buildCommand(pm.removeCmd, packages)

    private fun buildCommand(template: String?, packages: List<String>): String? {
        if (template == null) return null
        val names = packages
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.any { c -> c.isWhitespace() } }
        if (names.isEmpty()) return null
        return buildString {
            append(template)
            names.forEach { append(' ').append(shellQuote(it)) }
        }
    }

    /** Quote [s] for safe single-quoted interpolation into a POSIX shell string. */
    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** Guest env for pm commands — the apt family must never prompt. */
    fun guestEnvFor(pmId: String): Map<String, String> =
        if (pmId == "apt") mapOf("DEBIAN_FRONTEND" to "noninteractive") else emptyMap()
}

/**
 * Guest package operations behind the card kebab ("Install software" /
 * "Remove software"). One batch = ONE proot invocation for the whole
 * selection (never per package); every output line streams to [onLogLine]
 * and is surfaced in the software-manager sheet's log area.
 *
 * On a successful install the catalog ids (plus free-text package names)
 * are appended to [ContainerConfig.software]; on a successful remove they
 * are dropped. Failures leave the config untouched.
 */
class SoftwareOps(private val context: Context) {

    companion object {
        private const val TAG = "SoftwareOps"

        /** Container ids with a batch in flight — one guest pm run at a time. */
        private val inFlight = Collections.synchronizedSet(mutableSetOf<String>())
    }

    /** Install [catalogIds] (catalog apps) + [extraPackageNames] (raw names). */
    suspend fun install(
        containerId: String,
        catalogIds: List<String>,
        extraPackageNames: List<String> = emptyList(),
        onLogLine: (String) -> Unit = {}
    ): SoftwareOperationResult = runBatch(
        SoftwareManagerMode.INSTALL, containerId, catalogIds, extraPackageNames, onLogLine
    )

    /** Remove [catalogIds] (recorded software ids) + [extraPackageNames]. */
    suspend fun remove(
        containerId: String,
        catalogIds: List<String>,
        extraPackageNames: List<String> = emptyList(),
        onLogLine: (String) -> Unit = {}
    ): SoftwareOperationResult = runBatch(
        SoftwareManagerMode.REMOVE, containerId, catalogIds, extraPackageNames, onLogLine
    )

    /**
     * Services panel probe: is the sshd daemon alive inside the container?
     * Returns null when the answer is unknown (container gone, sshd not
     * recorded, rootfs missing or the proot probe itself failed) — the UI
     * shows UNKNOWN for that and hides the action buttons.
     */
    suspend fun sshdRunning(containerId: String): Boolean? = withContext(Dispatchers.IO) {
        val manager = ContainerManager(context)
        val container = manager.getContainer(containerId)
            ?: return@withContext null
        if (!GuestServices.sshdEnabled(container.software)) return@withContext null
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        if (!rootfs.isDirectory) return@withContext null
        try {
            val runner = ProotRunner(context, {}, ProotBinary.Purpose.SETUP)
            val output = runner.runWithOutput(
                rootfs.absolutePath,
                GuestServices.buildSshdStatusCommand()
            )
            val state = output.lineSequence()
                .map { it.trim() }
                .firstOrNull { it == "RUNNING" || it == "STOPPED" }
            when (state) {
                "RUNNING" -> true
                "STOPPED" -> false
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Services panel action: start or stop (NOT uninstall) the sshd daemon.
     * The services marker is untouched, so a stopped service still autostarts
     * on the next session boot.
     */
    suspend fun sshdServiceAction(
        containerId: String,
        start: Boolean,
        onLogLine: (String) -> Unit = {}
    ): SoftwareOperationResult = withContext(Dispatchers.IO) {
        val manager = ContainerManager(context)
        val container = manager.getContainer(containerId)
            ?: return@withContext SoftwareOperationResult(false, -1, "Environment not found.")
        if (!GuestServices.sshdEnabled(container.software)) {
            return@withContext SoftwareOperationResult(
                false, -1, "OpenSSH Server is not installed in this environment."
            )
        }
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        if (!rootfs.isDirectory) {
            return@withContext SoftwareOperationResult(
                false, -1, "The root filesystem for this environment is missing."
            )
        }
        if (!inFlight.add(containerId)) {
            return@withContext SoftwareOperationResult(
                false, -1, "Another package operation is still running for this environment."
            )
        }
        try {
            val command = if (start) {
                GuestServices.buildSshdStartCommand()
            } else {
                GuestServices.buildSshdKillCommand()
            }
            onLogLine("$ ${command.take(240)}")
            val exitCode = try {
                val runner = ProotRunner(context, onLogLine, ProotBinary.Purpose.SETUP)
                runner.executeCommand(rootfs.absolutePath, command)
            } catch (t: Throwable) {
                onLogLine("! guest exec failed: ${t.message}")
                Log.e(TAG, "sshdServiceAction(${if (start) "start" else "stop"}) failed", t)
                -1
            }
            if (exitCode == 0) {
                // The kill command always exits 0; the start command boots
                // sshd in the foreground of that guest invocation — probe the
                // real state so the message never lies.
                val running = sshdRunning(containerId)
                if (start && running == false) {
                    SoftwareOperationResult(
                        false, exitCode,
                        "SSH server did not come up — check the log above."
                    )
                } else {
                    val verb = if (start) "started" else "stopped"
                    onLogLine("✓ SSH server $verb.")
                    SoftwareOperationResult(
                        true, exitCode,
                        "SSH server $verb — port ${GuestServices.SSH_PORT}."
                    )
                }
            } else {
                SoftwareOperationResult(
                    false, exitCode,
                    "Service command exited with code $exitCode — check the log above."
                )
            }
        } finally {
            inFlight.remove(containerId)
        }
    }

    private suspend fun runBatch(
        mode: SoftwareManagerMode,
        containerId: String,
        catalogIds: List<String>,
        extraPackageNames: List<String>,
        onLogLine: (String) -> Unit
    ): SoftwareOperationResult = withContext(Dispatchers.IO) {
        val manager = ContainerManager(context)
        val container = manager.getContainer(containerId)
            ?: return@withContext SoftwareOperationResult(
                false, -1, "Environment not found — it may have been deleted."
            )
        val rootfs = File(manager.getContainerRootfsPath(containerId))
        if (!rootfs.isDirectory) {
            return@withContext SoftwareOperationResult(
                false, -1, "The root filesystem for this environment is missing."
            )
        }
        val pm = PackageManagerRegistry.forRootfsWithFallback(rootfs)
            ?: return@withContext SoftwareOperationResult(
                false, -1, "This distro has no supported package manager."
            )
        val verb = if (mode == SoftwareManagerMode.INSTALL) "install" else "remove"
        if ((if (mode == SoftwareManagerMode.INSTALL) pm.installCmd else pm.removeCmd) == null) {
            return@withContext SoftwareOperationResult(
                false, -1, "This distro's package manager cannot $verb packages automatically."
            )
        }
        if (!inFlight.add(containerId)) {
            return@withContext SoftwareOperationResult(
                false, -1, "Another package operation is still running for this environment."
            )
        }

        try {
            // Resolve ids → guest package names, skipping catalog apps that
            // this distro does not package (free-text names pass through).
            val catalogById = SoftwareCatalog.defaultCatalogue().associateBy { it.id }
            val names = mutableListOf<String>()
            val affectedIds = mutableListOf<String>()
            // OpenCode CLI ships through npm: the pm batch installs npm (or
            // nodejs where npm is bundled), then `npm i -g opencode-ai` runs
            // chained after it. Removal uninstalls the global first.
            val opencodeSelected = "opencode" in (catalogIds + extraPackageNames)
            // sshd rides the normal package path (its pkg name comes from
            // packageNameFor); the port/service setup chains around the pm run.
            val sshdSelected = GuestServices.SSHD_ID in (catalogIds + extraPackageNames)
            for (id in (catalogIds + extraPackageNames).distinct()) {
                if (id == "opencode") {
                    if (mode == SoftwareManagerMode.INSTALL) {
                        val npmPkg = SoftwarePackageManager.packageNameFor("npm", pm.id)
                            ?: SoftwarePackageManager.packageNameFor("nodejs", pm.id)
                        if (npmPkg == null) {
                            onLogLine("— OpenCode CLI is not packaged for this distro — skipped")
                        } else {
                            if (npmPkg !in names) names += npmPkg
                            affectedIds += id
                        }
                    } else {
                        // Removed via npm itself, not the distro package manager.
                        affectedIds += id
                    }
                    continue
                }
                val pkg = SoftwarePackageManager.resolveSoftwareId(id, pm.id)
                if (pkg == null) {
                    onLogLine("— ${catalogById[id]?.label ?: id} is not packaged for this distro — skipped")
                } else if (pkg !in names) {
                    names += pkg
                    affectedIds += id
                }
            }
            val opencodeOnly = opencodeSelected && names.isEmpty()
            if (names.isEmpty() && !opencodeOnly) {
                return@withContext SoftwareOperationResult(
                    false, -1, "Nothing to $verb — no installable packages selected."
                )
            }

            val pmCommand = if (names.isEmpty()) {
                null
            } else {
                if (mode == SoftwareManagerMode.INSTALL) {
                    SoftwarePackageManager.buildInstallCommand(pm, names)
                } else {
                    SoftwarePackageManager.buildRemoveCommand(pm, names)
                }
            } ?: if (opencodeOnly) {
                ""
            } else {
                return@withContext SoftwareOperationResult(
                    false, -1, "This distro's package manager cannot $verb packages automatically."
                )
            }
            val npmGlobal = SoftwarePackageManager.OPENCODE_NPM_PACKAGE
            // Command segments, joined with && in order: stop-side chains
            // first (remove), the pm batch in the middle, post-install chains
            // last (install). Each segment aborts the chain on failure.
            val segments = mutableListOf<String>()
            if (sshdSelected && mode == SoftwareManagerMode.REMOVE) {
                segments += GuestServices.buildSshdStopCommand()
            }
            if (opencodeSelected && mode == SoftwareManagerMode.REMOVE) {
                segments += "npm uninstall -g $npmGlobal"
            }
            if (pmCommand.isNotBlank()) {
                segments += pmCommand
            }
            if (opencodeSelected && mode == SoftwareManagerMode.INSTALL) {
                segments += "npm install -g $npmGlobal"
            }
            if (sshdSelected && mode == SoftwareManagerMode.INSTALL) {
                segments += GuestServices.buildSshdSetupCommand()
            }
            val command = segments.joinToString(" && ")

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
                Log.e(TAG, "runBatch($verb) failed", t)
                -1
            }

            // Bookkeeping must complete even when the caller's scope is
            // cancelled (sheet dismissed mid-run): NonCancellable guards the
            // exit-code read and the config.software update.
            withContext(NonCancellable) {
                if (exitCode == 0) {
                    // Record the ids on success only; failures never touch the config.
                    val updatedSoftware = if (mode == SoftwareManagerMode.INSTALL) {
                        (container.software + affectedIds).distinct()
                    } else {
                        container.software - affectedIds.toSet()
                    }
                    if (updatedSoftware != container.software) {
                        manager.updateContainer(container.copy(software = updatedSoftware))
                    }
                    // sshd bookkeeping: install the guest-side service files
                    // (starter + login hook + marker), or retire the marker
                    // entry on removal. Host-side writes — no proot needed.
                    var sshdNote: String? = null
                    if (sshdSelected && GuestServices.SSHD_ID in affectedIds) {
                        try {
                            if (mode == SoftwareManagerMode.INSTALL) {
                                writeGuestServiceFiles(rootfs)
                                sshdNote = "✓ SSH service enabled — port ${GuestServices.SSH_PORT}. " +
                                    "Connect: ssh <user>@<phone-ip> -p ${GuestServices.SSH_PORT}"
                            } else {
                                rewriteServicesMarker(rootfs) { it - GuestServices.SSHD_ID }
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "sshd service bookkeeping failed", t)
                            onLogLine("! sshd service marker update failed: ${t.message}")
                        }
                    }
                    val doneVerb = if (mode == SoftwareManagerMode.INSTALL) "Installed" else "Removed"
                    onLogLine("✓ $doneVerb ${names.size} package(s).")
                    sshdNote?.let { onLogLine(it) }
                    SoftwareOperationResult(true, 0, "$doneVerb ${names.size} package(s).")
                } else {
                    SoftwareOperationResult(
                        false,
                        exitCode,
                        "Package manager exited with code $exitCode — check the log above."
                    )
                }
            }
        } finally {
            inFlight.remove(containerId)
        }
    }

    /**
     * Deploy the OpenVM guest-service plumbing for a freshly installed sshd:
     * the idempotent starter script, the login-shell hook and the services
     * marker (existing marker entries are preserved).
     */
    private fun writeGuestServiceFiles(rootfs: File) {
        val script = File(rootfs, GuestServices.SERVICES_SCRIPT_REL)
        script.parentFile?.mkdirs()
        script.writeText(GuestServices.guestServicesScriptContent())
        script.setExecutable(true, false)
        script.setReadable(true, false)

        val hook = File(rootfs, GuestServices.SERVICES_PROFILE_HOOK_REL)
        hook.parentFile?.mkdirs()
        hook.writeText(GuestServices.guestServicesProfileHookContent())
        hook.setReadable(true, false)

        rewriteServicesMarker(rootfs) { it + GuestServices.SSHD_ID }
    }

    /** Rewrite the guest services marker with [transform] applied to its lines. */
    private fun rewriteServicesMarker(rootfs: File, transform: (Set<String>) -> Set<String>) {
        val marker = File(rootfs, GuestServices.SERVICES_MARKER_REL)
        val current = if (marker.isFile) {
            try {
                marker.readLines().filter { it.isNotBlank() }.toSet()
            } catch (_: Exception) {
                emptySet()
            }
        } else {
            emptySet()
        }
        val updated = transform(current)
        if (updated == current && marker.isFile) return
        marker.parentFile?.mkdirs()
        marker.writeText(GuestServices.servicesMarkerContent(updated))
    }
}
