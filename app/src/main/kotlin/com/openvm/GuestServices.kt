package com.openvm

/**
 * Guest "service" support for rootless proot containers (no systemd).
 *
 * OpenVM containers have no init system, so a service like sshd is a plain
 * daemon that OpenVM starts idempotently at session boot:
 *
 *  1. `/usr/local/bin/openvm-services` — tiny POSIX sh starter that reads
 *     `/etc/openvm/services` (one service id per line) and launches each
 *     one unless it is already running.
 *  2. `/etc/profile.d/zz-openvm-services.sh` — runs the starter on every
 *     login shell, which covers all terminal sessions (bash --login / sh -l).
 *  3. `openvm-launch` calls the starter too, so GUI boots bring services up.
 *
 * Everything below is pure — the command builders are unit-tested and the
 * caller ([SoftwareOps]) interpolates them into a single proot invocation.
 */
object GuestServices {

    /** TCP port sshd binds on. 8022: >1024 so the unprivileged app uid may bind it (proot shares the Android network namespace). */
    const val SSH_PORT = 8022

    /** Catalog id of the OpenSSH server entry ([com.openvm.ui.components.SoftwareCatalog]). */
    const val SSHD_ID = "sshd"

    /** Service marker inside the guest: one enabled service id per line. */
    const val SERVICES_MARKER_REL = "etc/openvm/services"

    /** Guest path of the idempotent service starter script. */
    const val SERVICES_SCRIPT_REL = "usr/local/bin/openvm-services"

    /** Guest path of the login-shell hook that runs the starter. */
    const val SERVICES_PROFILE_HOOK_REL = "etc/profile.d/zz-openvm-services.sh"

    /** Guest-side sshd_config drop managed by OpenVM. */
    private const val SSHD_CONFIG_BLOCK =
        "# --- OpenVM SSH service (port $SSH_PORT) ---\n" +
            "Port $SSH_PORT\n" +
            "PasswordAuthentication yes\n" +
            "UsePAM no\n"

    /**
     * One-shot sshd setup chain, appended AFTER a successful package install
     * with `&&` so a failed install never reconfigures the guest:
     *  - generate missing host keys (`ssh-keygen -A`),
     *  - create the privilege-separation dir (`mkdir -p /run/sshd`, best
     *    effort — Debian needs it, others already ship it),
     *  - neutralize any active Port / PasswordAuthentication / UsePAM lines
     *    (sshd_config is first-match-wins, so old lines must be retired),
     *  - append the OpenVM block (port + password login, no PAM — PAM is
     *    unreliable inside proot),
     *  - validate the config (`sshd -t`) and (re)start the daemon: HUP an
     *    already-running sshd so it reloads, else boot it.
     *
     * Uses `command -v` because sshd refuses relative re-exec paths and its
     * install prefix differs per distro (/usr/sbin on Debian/Alpine,
     * /usr/bin on Arch).
     */
    fun buildSshdSetupCommand(): String =
        "ssh-keygen -A && mkdir -p /run/sshd 2>/dev/null; " +
            "sed -i" +
            " -e 's/^[[:space:]]*Port[[:space:]].*/#OpenVM disabled (Port)/'" +
            " -e 's/^[[:space:]]*PasswordAuthentication[[:space:]].*/#OpenVM disabled (PasswordAuthentication)/'" +
            " -e 's/^[[:space:]]*UsePAM[[:space:]].*/#OpenVM disabled (UsePAM)/'" +
            " /etc/ssh/sshd_config" +
            " && printf '\\n$SSHD_CONFIG_BLOCK' >> /etc/ssh/sshd_config" +
            " && SSHD_BIN=\"\$(command -v sshd 2>/dev/null || echo /usr/sbin/sshd)\"" +
            " && \"\$SSHD_BIN\" -t" +
            " && { pidof sshd >/dev/null 2>&1 && kill -HUP \$(pidof sshd) 2>/dev/null; \"\$SSHD_BIN\"; }"

    /**
     * Stop sshd and drop it from the services marker before the package is
     * removed. Failure-tolerant (`|| true`) so removal never blocks on an
     * already-dead daemon; the marker edit is best-effort — the host side
     * rewrites the marker file anyway.
     */
    fun buildSshdStopCommand(): String =
        "{ pidof sshd >/dev/null 2>&1 && kill \$(pidof sshd) 2>/dev/null; } || true" +
            " ; sed -i '/^$SSHD_ID$/d' /$SERVICES_MARKER_REL 2>/dev/null || true"

    /**
     * Panel-only stop: kill the daemon but KEEP the services marker entry, so
     * the service comes back on the next session boot (or the panel Start
     * button). This is the difference between "stopped" and "uninstalled".
     */
    fun buildSshdKillCommand(): String =
        "{ pidof sshd >/dev/null 2>&1 && kill \$(pidof sshd) 2>/dev/null; } || true"

    /** Panel status probe: prints exactly one line, RUNNING or STOPPED. */
    fun buildSshdStatusCommand(): String =
        "pidof sshd >/dev/null 2>&1 && echo RUNNING || echo STOPPED"

    /**
     * Panel start: run the idempotent guest services starter (brings up every
     * enabled service, sshd included); if sshd is still absent afterwards
     * (starter missing or failed), boot it directly. Fails soft — the panel
     * re-probes and shows the real state either way.
     */
    fun buildSshdStartCommand(): String =
        "[ -x /$SERVICES_SCRIPT_REL ] && /$SERVICES_SCRIPT_REL 2>/dev/null; " +
            "pidof sshd >/dev/null 2>&1 || " +
            "{ SSH_BIN=\$(command -v sshd 2>/dev/null || echo /usr/sbin/sshd); \"\$SSH_BIN\"; }"

    /** Content of `/usr/local/bin/openvm-services` (POSIX sh, idempotent). */
    fun guestServicesScriptContent(): String = buildString {
        append("#!/bin/sh\n")
        append("# OpenVM guest services - started idempotently at session boot.\n")
        append("# Managed by the OpenVM app; edit /etc/openvm/services to enable a service.\n")
        append("MARKER=/").append(SERVICES_MARKER_REL).append('\n')
        append("[ -r \"\$MARKER\" ] || exit 0\n")
        append("SSH_BIN=\$(command -v sshd 2>/dev/null || echo /usr/sbin/sshd)\n")
        append("while IFS= read -r svc; do\n")
        append("    case \"\$svc\" in\n")
        append("        $SSHD_ID)\n")
        append("            if ! pidof sshd >/dev/null 2>&1 && [ -x \"\$SSH_BIN\" ]; then\n")
        append("                \"\$SSH_BIN\" 2>/dev/null || true\n")
        append("            fi\n")
        append("            ;;\n")
        append("    esac\n")
        append("done < \"\$MARKER\"\n")
        append("exit 0\n")
    }

    /** Content of `/etc/profile.d/zz-openvm-services.sh` (login-shell hook). */
    fun guestServicesProfileHookContent(): String =
        "# OpenVM: bring up enabled guest services (e.g. sshd on port $SSH_PORT) at shell boot.\n" +
            "[ -x /usr/local/bin/openvm-services ] && /usr/local/bin/openvm-services >/dev/null 2>&1 || true\n"

    /**
     * Marker body for the given enabled service ids (one per line, newline
     * terminated) — the exact format [guestServicesScriptContent] parses.
     */
    fun servicesMarkerContent(serviceIds: Collection<String>): String =
        serviceIds.filter { it.isNotBlank() }.joinToString("") { "$it\n" }

    /** True when [containerSoftware] (ContainerConfig.software) has sshd enabled. */
    fun sshdEnabled(containerSoftware: Collection<String>): Boolean = SSHD_ID in containerSoftware
}
