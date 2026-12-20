#!/usr/bin/env bash
# OpenVM distro-matrix boot helper — in-guest checks for ONE rootfs image.
#
# Contract (called by .github/workflows/distro-matrix.yml for scope=boot|full,
# AFTER the image tarball has been downloaded, sha256-verified, extracted into
# <rootfs-dir> and /usr/bin/qemu-aarch64-static copied into the rootfs):
#
#   boot-test.sh <rootfs-dir> <distro-name> <log-dir>
#
#   <distro-name> = the `distro` field of the manifest.json entry (e.g.
#   "archlinux"), used for the /etc/os-release ID assertion and for the
#   package-manager family map.
#
# HARD failures (non-zero exit, fails the matrix job):
#   - no guest shell found in the rootfs
#   - the chroot does not execute at all (binfmt/qemu broken, image unpacked
#     garbage — sha256 already guarantees content, so this means the image
#     itself cannot boot a shell)
#   - distro-ID mismatch between the manifest entry and /etc/os-release
#   - persistence probe not readable back through the chroot
#
# SOFT results (exit code recorded in the log, job keeps running):
#   - guest user tools unavailable → host-side /etc/passwd fallback
#   - package-manager step (per-family map, `timeout 600`)
#   - pm-not-applicable families (nixos/guix/slackware/openwrt/gentoo) are
#     skipped with a note instead of run

set -uo pipefail

ROOTFS="${1:?usage: boot-test.sh <rootfs-dir> <distro> <log-dir>}"
DISTRO="${2:?usage: boot-test.sh <rootfs-dir> <distro> <log-dir>}"
LOGDIR="${3:?usage: boot-test.sh <rootfs-dir> <distro> <log-dir>}"
mkdir -p "$LOGDIR"
STEPS="$LOGDIR/steps.log"

# Best-effort teardown of the bind mounts below (job VMs are ephemeral, but
# the runner workspace gets uploaded after the job — leave it clean).
cleanup_mounts() {
  sudo umount "$ROOTFS/dev/pts" 2>/dev/null || true
  sudo umount "$ROOTFS/dev"  2>/dev/null || true
  sudo umount "$ROOTFS/proc" 2>/dev/null || true
  sudo umount "$ROOTFS/sys"  2>/dev/null || true
}
trap cleanup_mounts EXIT

log()  { printf '%s\n' "$*" | tee -a "$STEPS"; }
fail() { printf '::error::%s\n' "$*" >&2; log "FAIL $*"; exit 1; }

# --- (0) log what the image ships, then install the harness resolver copy ---
# (The image's own resolv.conf is part of its content; the harness must not
#  depend on the runner's private DNS being embedded in shipped images.)
if sudo test -e "$ROOTFS/etc/resolv.conf"; then
  log "shipped /etc/resolv.conf: $(sudo cat "$ROOTFS/etc/resolv.conf" 2>/dev/null | tr '\n' ';')"
else
  log "shipped /etc/resolv.conf: (absent)"
fi
sudo rm -f "$ROOTFS/etc/resolv.conf"
sudo cp -L /etc/resolv.conf "$ROOTFS/etc/resolv.conf" \
  || fail "could not install the harness resolv.conf into $ROOTFS"

# --- (0b) /dev, /proc, /sys: the app bind-mounts these into the guest at -----
# runtime via PRoot; a raw chroot has NONE of them, and even something as
# basic as `cat x 2>/dev/null` fails when /dev/null does not exist (that is
# what made the first boot round report "cannot create /dev/null").
sudo mkdir -p "$ROOTFS/dev" "$ROOTFS/proc" "$ROOTFS/sys"
sudo mount --bind /dev  "$ROOTFS/dev"  2>/dev/null || log "note: /dev bind-mount unavailable"
sudo mount -t proc proc "$ROOTFS/proc" 2>/dev/null || log "note: /proc mount unavailable"
sudo mount --bind /sys  "$ROOTFS/sys"  2>/dev/null || log "note: /sys bind-mount unavailable"
# devpts: apt logs through a pty and some maintainer scripts test for it
# ("E: Can not write log ... posix_openpt (19: No such device)") — mount a
# private devpts so package scripts behave like they do on-device (the app
# bind-mounts /dev from Android, which carries /dev/pts).
sudo mkdir -p "$ROOTFS/dev/pts"
sudo mount -t devpts devpts "$ROOTFS/dev/pts" 2>/dev/null \
  || log "note: /dev/pts mount unavailable (apt log-channel falls back)"
if [ ! -c "$ROOTFS/dev/null" ]; then
  # bind-mount fallback: character devices are arch-neutral, create the
  # minimum set a shell/package-manager needs.
  sudo mknod -m 666 "$ROOTFS/dev/null"    c 1 3 2>/dev/null || true
  sudo mknod -m 666 "$ROOTFS/dev/zero"   c 1 5 2>/dev/null || true
  sudo mknod -m 666 "$ROOTFS/dev/random" c 1 8 2>/dev/null || true
  sudo mknod -m 666 "$ROOTFS/dev/urandom" c 1 9 2>/dev/null || true
fi
[ -c "$ROOTFS/dev/null" ] \
  || fail "$ROOTFS/dev/null missing — the guest shell cannot even redirect output"
log "guest /dev,/proc,/sys prepared (bind mounts; /dev/null present)"

# --- (0c) normalize FHS temp dirs (uid-separated chroots) -------------------
# Some base tarballs ship /tmp as 0755 root:root (verified: openvm-debian-
# minimal 1.0.0 — tar shows drwxr-xr-x ./tmp). On-device the app bind-mounts
# its own /tmp over this path so the mode never mattered there, but in a
# uid-separated chroot apt's sandboxed _apt user fails `mkstemp /tmp/apt.sig.*`
# with EACCES and the whole `apt-get update` breaks on a file mode, not on
# anything we meant to test. 1777 is the FHS sticky mode every distro ships.
sudo mkdir -p "$ROOTFS/tmp" "$ROOTFS/var/tmp"
sudo chmod 1777 "$ROOTFS/tmp" "$ROOTFS/var/tmp"

# --- (0d) apt sandbox OFF for the CI chroot only -----------------------------
# apt's privilege drop to the _apt user does a REAL setuid() and installs a
# seccomp filter — neither can be honored correctly inside a qemu-user-static
# chroot: the dropped process then hits EACCES on /tmp (debian/trixie, sqv
# method) or fails to exec the verifier outright (ubuntu/26.04, "Could not
# execute 'gpgv'"). The app's real runtime is PRoot, which flattens every
# guest uid onto the app uid — there is NO sandbox in the deployment model
# we ship. Configuring apt's documented sandbox override mirrors the real
# model instead of weakening the test: the package-manager gate keeps
# exercising repositories, dependency resolution and real installs.
case "$DISTRO" in
  debian|ubuntu|kali|pardus|deepin|trisquel|parrot|devuan|openkylin|aosc|alt)
    sudo mkdir -p "$ROOTFS/etc/apt/apt.conf.d"
    printf 'APT::Sandbox::User "root";\n' \
      | sudo tee "$ROOTFS/etc/apt/apt.conf.d/99-openvm-ci-sandbox" >/dev/null
    ;;
esac

# --- (1) resolve a guest shell (usr-merged images keep sh under /usr/bin) ---
GUEST_SH=""
for p in /bin/sh /usr/bin/sh /bin/bash /usr/bin/bash /usr/bin/dash /bin/busybox; do
  if sudo test -e "$ROOTFS$p"; then GUEST_SH="$p"; break; fi
done
[ -n "$GUEST_SH" ] || fail "no guest shell found in $ROOTFS"
log "guest shell: $GUEST_SH"

# Explicit interpreter: the workflow copies the x86_64 qemu-aarch64-static into
# the rootfs, so every guest run goes through it NATIVELY — no binfmt
# registration required (ubuntu-latest no longer ships a working qemu-user-static).
GUEST_QEMU=/usr/bin/qemu-aarch64-static
sudo test -x "$ROOTFS$GUEST_QEMU" \
  || fail "qemu-aarch64-static missing at $ROOTFS$GUEST_QEMU (workflow must copy it)"

# NixOS-family images are not FHS: every tool lives under
# /run/current-system/sw/bin (symlinks into /nix/store). A bare dash compiles in
# a default PATH that does not exist there, so every guest command exits 127 —
# pre-export the NixOS store PATH for those distros only.
case "$DISTRO" in
  nixos|nixos-full)
    GUEST_PREP='export PATH=/run/current-system/sw/bin:/nix/var/nix/profiles/system/sw/bin:/nix/var/nix/profiles/default/bin:/usr/bin:/bin; ' ;;
  guix)
    GUEST_PREP='export PATH=/root/.config/guix/current/bin:/var/guix/profiles/per-user/root/current-guix/bin:/usr/bin:/bin; ' ;;
  *) GUEST_PREP='' ;;
esac

# _guest <seconds> '<command string>' — the actual chroot invocation.
# `timeout` cannot wrap shell functions, so the wrapper is inlined here:
# every guest run is bounded (pm 600 s, the quick probes 60-120 s) so a
# wedged emulation cannot hang a matrix job until its 40-min timeout.
_guest() {
  local secs="$1"; shift
  local -a cmd=(sudo env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin HOME=/root TERM=dumb chroot "$ROOTFS" "$GUEST_QEMU")
  if [ "$GUEST_SH" = "/bin/busybox" ]; then
    cmd+=(/bin/busybox sh -c "${GUEST_PREP}$1")
  else
    cmd+=("$GUEST_SH" -c "${GUEST_PREP}$1")
  fi
  if [ "$secs" -gt 0 ]; then
    timeout "$secs" "${cmd[@]}"
  else
    "${cmd[@]}"
  fi
}
guest()   { _guest 0 "$@"; }        # unbounded (host-side failure paths)
guest_t() { local s="$1"; shift; _guest "$s" "$@"; }

# --- (2) boot: the guest shell must execute and read /etc/os-release -------
# `cat` is NOT assumed: sparse minimal images (pre-2026-12 nixos/guix) ship
# /usr/bin EMPTY, and non-FHS stores put coreutils outside the classic PATH —
# the `while read` tail is a pure shell-builtin fallback that still proves
# the guest can open and read a filesystem path.
if guest_t 120 'cat /etc/os-release 2>/dev/null || { [ -f /etc/os-release ] && while IFS= read -r l; do echo "$l"; done < /etc/os-release; } || echo "(no /etc/os-release)"' \
     > "$LOGDIR/os-release.txt" 2>&1; then
  log "chroot boot ok; /etc/os-release:"
  sed 's/^/  | /' "$LOGDIR/os-release.txt" | tee -a "$STEPS"
else
  fail "chroot boot failed: guest shell $GUEST_SH did not execute (binfmt/qemu or image broken)"
fi

# --- (3) assert the distro ID matches the manifest entry -------------------
# expected os-release ID token per manifest distro name; families whose ID
# differs from the catalog name get an explicit map entry (arch, opensuse,
# nixos). Unmapped distros are skipped with a note, not failed.
expected_id=""
case "$DISTRO" in
  debian)                     expected_id="debian" ;;
  ubuntu)                     expected_id="ubuntu" ;;
  kali)                       expected_id="kali" ;;
  alpine)                     expected_id="alpine" ;;
  archlinux)                  expected_id="arch" ;;
  manjaro)                    expected_id="manjaro" ;;
  artix)                      expected_id="artix" ;;
  fedora)                     expected_id="fedora" ;;
  opensuse|opensuse-tumbleweed) expected_id="opensuse" ;;
  rocky)                      expected_id="rocky" ;;
  void)                       expected_id="void" ;;
  nixos|nixos-full)           expected_id="nixos" ;;
  guix)                       expected_id="guix" ;;
  *) log "id-assert-skipped (no ID map entry for distro '$DISTRO')" ;;
esac
if [ -n "$expected_id" ]; then
  if grep -Eq "^(ID|ID_LIKE)=.*\b${expected_id}\b" "$LOGDIR/os-release.txt"; then
    log "distro id assert ok: os-release matches '$expected_id'"
  elif grep -q '^(no /etc/os-release)' "$LOGDIR/os-release.txt"; then
    log "id-assert-skipped (image ships no /etc/os-release)"
  else
    fail "distro id mismatch: manifest distro '$DISTRO' expects '$expected_id' but os-release says: $(grep -E '^(ID|ID_LIKE)=' "$LOGDIR/os-release.txt" | tr '\n' ' ')"
  fi
fi

# --- (4) create the citest user (guest tools, host-side /etc/passwd fallback)
# NixOS/Guix containers ship no useradd/adduser in the guest — for them (and
# any other sparse image) the user is created host-side; the hard gate is the
# probe read-back below, not the creation mechanism.
if guest_t 120 'useradd -m -u 1234 citest 2>/dev/null || adduser -D -u 1234 citest' \
     > "$LOGDIR/useradd.log" 2>&1; then
  log "guest user creation ok (useradd/adduser)"
else
  log "guest user tools unavailable (rc=$?) — host-side /etc/passwd fallback"
  sudo mkdir -p "$ROOTFS/home/citest"
  if ! sudo grep -q '^citest:' "$ROOTFS/etc/passwd" 2>/dev/null; then
    printf 'citest:x:1234:1234:CI test user:/home/citest:/bin/sh\n' \
      | sudo tee -a "$ROOTFS/etc/passwd" >/dev/null
  fi
  if ! sudo grep -q '^citest:' "$ROOTFS/etc/group" 2>/dev/null; then
    printf 'citest:x:1234:\n' | sudo tee -a "$ROOTFS/etc/group" >/dev/null
  fi
fi

# --- (5) persistence probe: write host-side, read back through the chroot ---
PROBE="openvm-matrix-probe:${DISTRO}"
sudo mkdir -p "$ROOTFS/home/citest"
printf '%s\n' "$PROBE" | sudo tee "$ROOTFS/home/citest/probe.txt" >/dev/null
sudo chown -R 1234:1234 "$ROOTFS/home/citest" 2>/dev/null \
  || sudo chown 1234 "$ROOTFS/home/citest/probe.txt" 2>/dev/null || true
BACK="$(guest_t 60 'cat /home/citest/probe.txt 2>/dev/null || { while IFS= read -r l; do echo "$l"; done < /home/citest/probe.txt; }' 2>&1)" \
  || fail "probe read-back failed: chroot could not read /home/citest/probe.txt"
[ "$BACK" = "$PROBE" ] \
  || fail "probe mismatch: wrote '$PROBE' but chroot read back '$BACK'"
log "persistence probe ok: chroot read back '$PROBE'"

# --- (6) package-manager step (per-family map, `timeout 600`, soft result) --
# Non-fatal by design: repo reachability/keys vary per distro and are not part
# of image integrity. The exit code is recorded in steps.log and the full
# output in pm.log (both end up in the dm-<image> artifact).
PM_CMD=""
case "$DISTRO" in
  debian|ubuntu|kali|pardus|deepin|trisquel|parrot|devuan|openkylin|aosc|alt)
    PM_CMD="apt-get update && apt-get install -y file" ;;
  alpine|chimera|adelie|wolfi)
    PM_CMD="apk update && apk add file" ;;
  archlinux|manjaro|artix)
    PM_CMD="pacman -Sy --noconfirm tree" ;;
  fedora|rocky|alma|centos|ubi|oracle|amazonlinux|openeuler|mageia|tencentos|anolis)
    PM_CMD="dnf -y install tree || microdnf -y install tree || tdnf -y install tree" ;;
  photon)            PM_CMD="tdnf -y install tree || dnf -y install tree" ;;
  azurelinux)        PM_CMD="tdnf -y install tree || dnf -y install tree" ;;
  opensuse|opensuse-tumbleweed)
    PM_CMD="zypper -n install tree" ;;
  void)              PM_CMD="xbps-install -Sy tree" ;;
  nixos|nixos-full|guix|slackware|openwrt|gentoo)
    log "pm-not-applicable: $DISTRO (immutable store / no usable pm in the container)" ;;
  *)                 log "pm-not-applicable: unknown distro family '$DISTRO'" ;;
esac
if [ -n "$PM_CMD" ]; then
  if guest_t 600 "$PM_CMD" > "$LOGDIR/pm.log" 2>&1; then
    log "package manager ok: $PM_CMD"
  else
    rc=$?
    log "package manager FAILED (exit $rc, non-fatal): $PM_CMD"
    printf '::warning::%s: package-manager step exited %s (see pm.log in the dm artifact)\n' \
      "$DISTRO" "$rc" >&2
  fi
fi

# --- (6b) opencode.ai CLI terminal test (opt-in via DM_OPCODE_TEST=1) -------
# Proves a THIRD-PARTY aarch64 CLI — the opencode.ai coding agent (Bun binary,
# ~130 MB) — can be downloaded over guest networking, installed through the
# normal PATH and EXECUTED inside the container: `opencode --version` must run
# and print a version string. This is the "terminal runs real CLI software"
# gate: ca-certificates + curl via the distro's own package manager, HTTPS
# download from GitHub releases, tar extraction, /usr/local/bin install.
# SOFT result by design (exit code + full output recorded in opencode.log):
# qemu-user emulation may not implement every Bun syscall — the authoritative
# gate for this test is a real arm64 device (PRoot on the Android kernel); a
# qemu failure is recorded, never silently dropped, and never counted as pass.
if [ "${DM_OPCODE_TEST:-0}" = "1" ]; then
  OPC_LOG="$LOGDIR/opencode.log"
  : > "$OPC_LOG"
  case "$DISTRO" in
    nixos|nixos-full|guix|slackware|openwrt|gentoo)
      log "opencode-test-skipped: $DISTRO (no usable package manager in the container)" ;;
    *)
      # (a) ensure curl + CA certificates through the distro's own package manager
      CURL_DEPS=""
      if ! guest_t 60 'command -v curl >/dev/null 2>&1'; then
        log "opencode: curl missing — installing via package manager"
        case "$DISTRO" in
          debian|ubuntu|kali|pardus|deepin|trisquel|parrot|devuan|openkylin|aosc|alt)
            CURL_DEPS="apt-get update && apt-get install -y --no-install-recommends ca-certificates curl" ;;
          alpine|chimera|adelie|wolfi)
            CURL_DEPS="apk update && apk add ca-certificates curl" ;;
          archlinux|manjaro|artix)
            CURL_DEPS="pacman -Sy --noconfirm curl" ;;
          fedora|rocky|alma|centos|ubi|oracle|amazonlinux|openeuler|mageia|tencentos|anolis)
            CURL_DEPS="dnf -y install curl ca-certificates || microdnf -y install curl ca-certificates || tdnf -y install curl ca-certificates" ;;
          photon|azurelinux)
            CURL_DEPS="tdnf -y install curl ca-certificates || dnf -y install curl ca-certificates" ;;
          opensuse|opensuse-tumbleweed)
            CURL_DEPS="zypper -n install curl ca-certificates" ;;
          void)
            CURL_DEPS="xbps-install -Sy curl" ;;
          *) log "opencode-test-skipped: no package-manager map for '$DISTRO'" ;;
        esac
        if [ -n "$CURL_DEPS" ]; then
          if guest_t 300 "$CURL_DEPS" >> "$OPC_LOG" 2>&1; then
            log "opencode: curl + ca-certificates installed"
          else
            log "opencode curl-install FAILED (exit $?, soft): cannot fetch without curl"
            printf '::warning::%s: opencode curl-install failed (see opencode.log in the dm artifact)\n' "$DISTRO" >&2
          fi
        fi
      else
        log "opencode: curl already present in the image"
      fi
      # (b) HTTPS download of the official arm64 tarball through guest networking
      if guest_t 60 'command -v curl >/dev/null 2>&1'; then
        if guest_t 600 'curl -fSL --retry 3 --connect-timeout 20 -o /tmp/opencode.tgz https://github.com/sst/opencode/releases/latest/download/opencode-linux-arm64.tar.gz' >> "$OPC_LOG" 2>&1; then
          SZ="$(guest_t 30 'wc -c < /tmp/opencode.tgz 2>/dev/null' 2>/dev/null | tr -d '[:space:]')"
          log "opencode: tarball downloaded (${SZ:-?} bytes)"
          # (c) extract, install on the standard PATH, execute --version.
          #     PATH mirrors the device's guest PATH exactly (ProotRunner:
          #     /usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin)
          #     — the harness guest PATH deliberately lacks /usr/local/bin,
          #     so export it here or the probe reads "command not found".
          if guest_t 300 'mkdir -p /tmp/ocx && tar -xzf /tmp/opencode.tgz -C /tmp/ocx && cp /tmp/ocx/opencode /usr/local/bin/opencode && chmod 0755 /usr/local/bin/opencode' >> "$OPC_LOG" 2>&1; then
            log "opencode: installed to /usr/local/bin/opencode"
            VER="$(guest_t 300 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; opencode --version' 2>&1)"
            RC=$?
            if [ $RC -eq 0 ] && [ -n "$VER" ]; then
              log "opencode: EXECUTED OK — version: $(printf '%s' "$VER" | head -1)"
            else
              log "opencode --version FAILED (exit $RC, soft — qemu may lack a syscall; authoritative gate is a real arm64 device)"
              printf '::warning::%s: opencode --version exited %s (see opencode.log in the dm artifact)\n' "$DISTRO" "$RC" >&2
            fi
            printf '%s\n' "$VER" > "$LOGDIR/opencode-version.txt"
          else
            log "opencode extract/install FAILED (exit $?, soft)"
            printf '::warning::%s: opencode extract/install failed (see opencode.log in the dm artifact)\n' "$DISTRO" >&2
          fi
        else
          log "opencode download FAILED (exit $?, soft — guest networking/repositories)"
          printf '::warning::%s: opencode download failed (see opencode.log in the dm artifact)\n' "$DISTRO" >&2
        fi
      fi
      ;;
  esac
fi

log "boot test complete for $DISTRO (rootfs=$ROOTFS)"
exit 0
