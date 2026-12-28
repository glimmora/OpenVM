#!/usr/bin/env bash
# fetch-native-deps.sh — stage the prebuilt (REQUIRED) + optional native runtime
# pieces for the arm64 APK.
#
# CI contract (called as):  bash scripts/fetch-native-deps.sh --out out/native --allow-missing
#   env: ANDROID_NDK_HOME or ANDROID_NDK (NDK 28.x, host linux x86_64) — needed
#        for the REQUIRED toybox source build below.
#
#   REQUIRED (missing => exit 1, even with --allow-missing):
#     <out>/jniLibs/arm64-v8a/libtoybox.so   host-side busybox-style toolbox
#   OPTIONAL (missing => warning only; with --allow-missing a fetch error is
#   skipped gracefully, without it an optional fetch error is fatal):
#     <out>/assets/pulse/libpulseaudio_exec.so        Termux pulseaudio 17 daemon (runtime-extracted)
#     <out>/assets/pulse/libpulse.so                  PA client lib (daemon dep)
#     <out>/assets/pulse/libpulsecore-17.0.so          PA core (daemon dep)
#     <out>/assets/pulse/libprotocol-native.so         PA native protocol lib
#     <out>/assets/pulse/libpulsecommon-*.so           PA common helpers
#     <out>/assets/pulse/libdbus-1.so                  D-Bus client lib (PA dep)
#     <out>/assets/pulse/{libltdl,libiconv,libsndfile,libsoxr,libspeexdsp,
#         libFLAC,libogg,libopus,libvorbis,libvorbisenc,libmp3lame,libmpg123,
#         libandroid-execinfo}.so                      full DT_NEEDED closure of the
#                                                       host PA daemon (readelf-
#                                                       verified; without it the
#                                                       daemon dies with CANNOT
#                                                       LINK EXECUTABLE on-device)
#     <out>/assets/pulse/module-native-protocol-tcp.so PA TCP module (guest audio)
#     <out>/assets/pulse/module-aaudio-sink.so         PA Android sink module
#
# Everything below is PINNED (version + sha256) — no "latest release" lookups
# at run time; bump pins deliberately. Verified against upstream on 2026-12-09.
#
#   • toybox:  REQUIRED — delegated to scripts/build-toybox.sh, which pins
#     landley/toybox tag 0.8.15 (commit a57b091d05ec366dcd4dd737784c03761cb6a4b1)
#     and extends toybox's android_miniconfig with the xzcat applet the app's
#     .tar.xz restore path needs (ExtractionUtils). termux-main has NO toybox
#     package (verified in the aarch64 Packages index), hence the source build.
#   • pulseaudio 17.0-5 / dbus 1.16.6 + the PA runtime closure (libltdl,
#     libiconv, libsndfile, libsoxr, speexdsp, libFLAC, libogg, libopus,
#     libvorbis, libmp3lame, libmpg123, libandroid-execinfo): pinned Termux
#     aarch64 .debs (16 KB aligned, extracted with ar(1)+tar(1)). The closure
#     is the exact DT_NEEDED set of bin/pulseaudio + libpulsecore +
#     libpulsecommon + module-native-protocol-tcp + module-aaudio-sink;
#     scripts/verify-apk-native.sh enforces no shipped ELF has a dangling
#     DT_NEEDED entry.
#   • apk-tools: NOT packaged in termux-main and no other pinned binary source
#     exists => always SKIP + warning (TawcrootAlpineSupport degrades
#     gracefully when libapk.so is absent).
set -euo pipefail

SCRIPT_NAME="$(basename "$0")"
log()  { echo "[$SCRIPT_NAME] $*"; }
warn() { echo "[$SCRIPT_NAME] WARNING: $*" >&2; }
die()  { echo "[$SCRIPT_NAME] ERROR: $*" >&2; exit 1; }

usage() {
    cat <<EOF
Usage: bash scripts/$SCRIPT_NAME --out <dir> [--allow-missing]

  --out <dir>        output root (CI uses: --out out/native)
  --allow-missing    tolerate fetch/build errors for OPTIONAL components
                     (the REQUIRED toybox is never optional)
EOF
}

# ── pins ─────────────────────────────────────────────────────────────────────
# toybox is built by scripts/build-toybox.sh (pin lives there);
# this script only stages the optional Termux .debs pinned below.

PULSE_VERSION="17.0-5"   # Termux pulseaudio 17 (matches HostPulseAudioServer.kt)
PULSE_DEB_URL="https://packages.termux.dev/apt/termux-main/pool/main/p/pulseaudio/pulseaudio_17.0-5_aarch64.deb"
PULSE_DEB_SHA256="4e110e32007fee5aaf67cfa2f35ae67c11ed53f45da857d0def426e2ca66f8c8"

DBUS_VERSION="1.16.6"
DBUS_DEB_URL="https://packages.termux.dev/apt/termux-main/pool/main/d/dbus/dbus_1.16.6_aarch64.deb"
DBUS_DEB_SHA256="7fdc2d7891b80504808e762e010aff221555f7e7b66ad89b3a19e56add490e1b"

# PulseAudio runtime-dependency closure — each line stages the listed libs
# from $PREFIX/lib of the pinned .deb (format: label|url|sha256|lib,lib,...).
# Versions + sha256 from the termux-main aarch64 Packages index (verified
# 2026-12-27; every entry 16 KB LOAD-aligned).
PA_RUNTIME_DEPS="
libltdl|https://packages.termux.dev/apt/termux-main/pool/main/libl/libltdl/libltdl_2.6.2_aarch64.deb|7b4643fe9d0ab42c0c3c8a1018640816bdb43d422f2268a5e4ea80675624f539|libltdl.so
libiconv|https://packages.termux.dev/apt/termux-main/pool/main/libi/libiconv/libiconv_1.19.1_aarch64.deb|a1c6323eff4f660e16ae6f5832356444b3269c19a4f61146355a49e7c4be5ed1|libiconv.so
libsndfile|https://packages.termux.dev/apt/termux-main/pool/main/libs/libsndfile/libsndfile_1.2.2-3_aarch64.deb|1e1fb77b14ec26f3ff6ded069e9ec816ab7535ae5d074122c6727b0f59d8aff3|libsndfile.so
libsoxr|https://packages.termux.dev/apt/termux-main/pool/main/libs/libsoxr/libsoxr_0.1.3-8_aarch64.deb|a1c5f66aae3b9900e9a492b43901b2b98586870c7905feb9f3c835cc9af464be|libsoxr.so
speexdsp|https://packages.termux.dev/apt/termux-main/pool/main/s/speexdsp/speexdsp_1.2.1-1_aarch64.deb|21cd5d122a8d24dffb9b2926dff7059f8f42cde7c5a91f27ea5c9b4f40356be0|libspeexdsp.so
libflac|https://packages.termux.dev/apt/termux-main/pool/main/libf/libflac/libflac_1.5.0-1_aarch64.deb|d1d6fcac6fd6d15c36f34464cb01d5e2140e321d8448dfc396cd7eb1536b1f6c|libFLAC.so
libogg|https://packages.termux.dev/apt/termux-main/pool/main/libo/libogg/libogg_1.3.6-1_aarch64.deb|4f1700a532f251ad3600f44f88cd764f1f6b0542d3343391117944b47a92802d|libogg.so
libopus|https://packages.termux.dev/apt/termux-main/pool/main/libo/libopus/libopus_1.6.1_aarch64.deb|005a9335ce0ec0f510bbe6e0229c901d6f920cc375fcda56461e96cef70f8ff0|libopus.so
libvorbis|https://packages.termux.dev/apt/termux-main/pool/main/libv/libvorbis/libvorbis_1.3.7-4_aarch64.deb|6bfd70c4b570b85594bd06116b75a6f8109ec58cbc123e938b630a6eefdedf4e|libvorbis.so,libvorbisenc.so
libmp3lame|https://packages.termux.dev/apt/termux-main/pool/main/libm/libmp3lame/libmp3lame_4.1_aarch64.deb|a7d6c13c198f719d519e06e324436bea2f9d8dd4b3433e5acba1d8dfe744255d|libmp3lame.so
libmpg123|https://packages.termux.dev/apt/termux-main/pool/main/libm/libmpg123/libmpg123_1.33.7_aarch64.deb|883b104faae53820b2e758363300ccf99e28f627a263d766af61ae07b73b07b3|libmpg123.so
libandroid-execinfo|https://packages.termux.dev/apt/termux-main/pool/main/liba/libandroid-execinfo/libandroid-execinfo_0.1-3_aarch64.deb|725dd2c6da7fc96e860fcc928e18aa9fb0e85e0bdcaf4f8ce0f0654ca6860fc2|libandroid-execinfo.so
"

# ── args ─────────────────────────────────────────────────────────────────────
OUT=""
ALLOW_MISSING=0
while [ $# -gt 0 ]; do
    case "$1" in
        --out)   [ $# -ge 2 ] || die "--out needs a value"; OUT="$2"; shift 2 ;;
        --out=*) OUT="${1#--out=}"; shift ;;
        --allow-missing) ALLOW_MISSING=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) die "unknown argument: $1 (see --help)" ;;
    esac
done
[ -n "$OUT" ] || { usage >&2; die "--out is required"; }

JNILIBS="$OUT/jniLibs/arm64-v8a"
ASSETS="$OUT/assets"
mkdir -p "$JNILIBS" "$ASSETS/pulse"
REPO="$(cd "$(dirname "$0")/.." && pwd)"

# Optional fetch failure policy: skip (or die in strict mode).
optional_fail() {
    if [ "$ALLOW_MISSING" = "1" ]; then
        warn "$* — SKIP (--allow-missing)"
        return 0
    fi
    die "$* (run with --allow-missing to downgrade this to a warning)"
}

# ── NDK (only via the two documented env vars) ───────────────────────────────
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}"
[ -n "$NDK" ] || die "neither ANDROID_NDK_HOME nor ANDROID_NDK is set (needed for the REQUIRED toybox build)"
[ -d "$NDK" ] || die "NDK dir not found: $NDK"
PREBUILT="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
[ -d "$PREBUILT" ] || die "expected NDK toolchain dir not found: $PREBUILT"

WORK="$(mktemp -d)"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

# download <dest> <url> [<url>...]  — try URLs in order, fail hard.
download() {
    local dest="$1"; shift
    local url
    for url in "$@"; do
        log "download: $url"
        if curl -fsSL --retry 3 --retry-delay 2 --max-time 300 -o "$dest" "$url"; then
            return 0
        fi
        warn "download failed: $url"
    done
    return 1
}

sha_ok() {
    local file="$1" want="$2" got
    got="$(sha256sum "$file" | awk '{print $1}')"
    [ "$got" = "$want" ]
}

extract_deb() {
    # extract_deb <deb> <dest-dir>
    local deb="$1" dir="$2" data_member
    mkdir -p "$dir/ardir"
    ( cd "$dir/ardir" && ar x "$deb" )
    data_member="$( (cd "$dir/ardir" && ls data.tar.* | head -1) )"
    [ -n "$data_member" ] || { warn "no data.tar.* in $deb"; return 1; }
    tar -xaf "$dir/ardir/$data_member" -C "$dir"
    rm -rf "$dir/ardir"
}

# Print the minimum PT_LOAD p_align of an ELF as a decimal number.
# Handles both readelf Align spellings ("0x4000" and "2**14"); empty if none.
# The `|| true` inside the braces matters: readelf(1) exits non-zero on a
# non-ELF input, and with set -e/pipefail an unchecked failure would abort
# the whole script instead of being reported.
elf_min_load_align() {
    { readelf -lW "$1" 2>/dev/null || true; } | awk '
        function hx(s,  i, c, d, n) {
            s = tolower(substr(s, 3)); n = 0
            for (i = 1; i <= length(s); i++) {
                c = substr(s, i, 1)
                if (c >= "0" && c <= "9") d = c + 0
                else                       d = index("abcdef", c) + 9
                n = n * 16 + d
            }
            return n
        }
        $1 == "LOAD" {
            v = $NF
            if (v ~ /^0[xX]/)      { v = hx(v) }
            else if (v ~ /^2\*\*/) { v = 2 ^ (substr(v, 4) + 0) }
            else if (v !~ /^[0-9]+$/) { next }
            if (m == "" || v + 0 < m) m = v + 0
        }
        END { if (m != "") print m }'
}

# Optional-component alignment report (informational only — the REQUIRED
# toybox gate lives in scripts/build-toybox.sh, the APK gate in
# scripts/verify-apk-native.sh).
report_align() {
    command -v readelf >/dev/null 2>&1 || return 0
    local align; align="$(elf_min_load_align "$1")"
    [ -n "$align" ] || return 0
    if [ "$align" -lt 16384 ]; then
        warn "  $(basename "$1"): LOAD p_align=$align < 16384 (informational, optional component)"
    else
        log "  $(basename "$1"): LOAD p_align=$align (>= 16 KB)"
    fi
}

# ════════════════════════════════════════════════════════════════════════════
# REQUIRED: libtoybox.so — delegated to scripts/build-toybox.sh, the
# repo's pinned toybox builder (landley/toybox tag 0.8.15, android_miniconfig
# + the xzcat applet the app needs, NDK cross-build, own 16 KB gate).
# ════════════════════════════════════════════════════════════════════════════
build_toybox() {
    local delegate="$REPO/scripts/build-toybox.sh"
    [ -f "$delegate" ] || die "toybox: scripts/build-toybox.sh not found in this repo (REQUIRED)"
    log "toybox (REQUIRED) — delegating to ${delegate#"$REPO"/}"
    # The delegate fails hard on its own (commit pin, applet config, build,
    # 16 KB alignment) — exactly the REQUIRED semantics we need here.
    if ! bash "$delegate" --ndk "$NDK" --out "$JNILIBS" --api 34; then
        die "toybox: scripts/build-toybox.sh failed (REQUIRED)"
    fi
    local dst="$JNILIBS/libtoybox.so"
    [ -f "$dst" ] || die "toybox: delegate finished but $dst was not produced (REQUIRED)"
    if command -v file >/dev/null 2>&1; then
        local desc; desc="$(file -b "$dst")"
        case "$desc" in
            *"aarch64"*) log "toybox: $desc" ;;
            *) die "toybox: not an aarch64 ELF: $desc" ;;
        esac
    fi
    log "toybox: staged $dst ($(stat -c %s "$dst") bytes)"
}

# ════════════════════════════════════════════════════════════════════════════
# OPTIONAL: Termux pulseaudio 17 (daemon + modules) and D-Bus, from pinned .debs.
# ════════════════════════════════════════════════════════════════════════════
# Generic: download a pinned .deb, verify sha256, stage the listed libs from
# $PREFIX/lib into jniLibs. Used for the PA runtime closure (each entry is
# OPTIONAL: a fetch failure skips with a warning under --allow-missing).
stage_deb_libs() {
    # stage_deb_libs <label> <url> <sha256> <lib>[,<lib>...]
    local label="$1" url="$2" want="$3" libs="$4"
    local deb="$WORK/${label}.deb" ext="$WORK/${label}"
    if ! download "$deb" "$url" || ! sha_ok "$deb" "$want" || ! extract_deb "$deb" "$ext"; then
        optional_fail "${label}: download/verify/extract failed"; return 0
    fi
    local prefix="$ext/data/data/com.termux/files/usr" f staged=0
    local IFS=','
    for f in $libs; do
        if [ -f "$prefix/lib/$f" ]; then
            cp -f "$prefix/lib/$f" "$ASSETS/pulse/$f"
            report_align "$ASSETS/pulse/$f"
            log "  + assets/pulse/$f"
            staged=$((staged + 1))
        else
            warn "  $f not found in $label deb"
        fi
    done
    unset IFS
    [ "$staged" -gt 0 ] || optional_fail "${label}: no libs staged"
}

fetch_pulseaudio() {
    log "pulseaudio ${PULSE_VERSION} (optional)"
    local deb="$WORK/pulseaudio.deb" ext="$WORK/pulse"
    if ! download "$deb" "$PULSE_DEB_URL"; then
        optional_fail "pulseaudio: deb download failed"; return 0
    fi
    if ! sha_ok "$deb" "$PULSE_DEB_SHA256"; then
        optional_fail "pulseaudio: sha256 mismatch"; return 0
    fi
    if ! extract_deb "$deb" "$ext"; then
        optional_fail "pulseaudio: deb extract failed"; return 0
    fi
    local prefix="$ext/data/data/com.termux/files/usr"
    local f

    # Explicit mapping (must match HostPulseAudioServer.kt expectations).
    # The whole pulse stack ships under assets/pulse/ and is extracted at
    # RUNTIME by HostPulseAudioServer: a 5.6 MB lib/arm64-v8a set made
    # installd's install-time native-lib extraction time out on slow devices
    # (INSTALL_FAILED_INTERNAL_ERROR: Failed to extract native libraries,
    # res=-110) — the exec-able engines alone extract in a fraction of it.
    f="$prefix/bin/pulseaudio"
    if [ -f "$f" ]; then
        cp -f "$f" "$ASSETS/pulse/libpulseaudio_exec.so" && chmod 755 "$ASSETS/pulse/libpulseaudio_exec.so"
        report_align "$ASSETS/pulse/libpulseaudio_exec.so"
        log "  + assets/pulse/libpulseaudio_exec.so"
    else
        warn "  pulseaudio daemon binary not found in deb (mapping uncertain)"
    fi
    # The daemon's own DT_NEEDED siblings from the SAME deb — libpulse.so and
    # libpulsecore-17.0.so were previously NOT staged, so the daemon died with
    # CANNOT LINK EXECUTABLE on-device and audio silently never started.
    for f in libpulse.so libpulsecore-17.0.so; do
        if [ -f "$prefix/lib/$f" ]; then
            cp -f "$prefix/lib/$f" "$ASSETS/pulse/$f"
            report_align "$ASSETS/pulse/$f"
            log "  + assets/pulse/$f"
        else
            warn "  $f not found in deb"
        fi
    done
    f="$prefix/lib/libprotocol-native.so"
    if [ -f "$f" ]; then
        cp -f "$f" "$ASSETS/pulse/libprotocol-native.so"
        log "  + assets/pulse/libprotocol-native.so"
    else
        warn "  libprotocol-native.so not found in deb"
    fi
    for f in "$prefix"/lib/libpulsecommon-*.so; do
        [ -f "$f" ] || continue
        cp -f "$f" "$ASSETS/pulse/"
        log "  + assets/pulse/$(basename "$f")"
    done
    f="$prefix/lib/pulseaudio/modules/module-native-protocol-tcp.so"
    if [ -f "$f" ]; then
        cp -f "$f" "$ASSETS/pulse/module-native-protocol-tcp.so"
        log "  + assets/pulse/module-native-protocol-tcp.so"
    else
        warn "  module-native-protocol-tcp.so not found in deb"
    fi
    f="$prefix/lib/pulseaudio/modules/module-aaudio-sink.so"
    if [ -f "$f" ]; then
        cp -f "$f" "$ASSETS/pulse/module-aaudio-sink.so"
        log "  + assets/pulse/module-aaudio-sink.so"
    else
        warn "  module-aaudio-sink.so not found in deb"
    fi
}

# Full DT_NEEDED closure of the host PA daemon (readelf-verified against the
# pinned debs): without these the daemon cannot link, and half-shipping it is
# exactly the class of bug verify-apk-native.sh now gates at APK level.
fetch_pa_runtime_deps() {
    log "pulseaudio runtime dependency closure (optional)"
    local entry label url sha libs
    while IFS='|' read -r label url sha libs; do
        [ -n "$label" ] || continue
        stage_deb_libs "$label" "$url" "$sha" "$libs"
    done <<EOF
$PA_RUNTIME_DEPS
EOF
}

fetch_dbus() {
    log "dbus ${DBUS_VERSION} (optional)"
    local deb="$WORK/dbus.deb" ext="$WORK/dbus"
    if ! download "$deb" "$DBUS_DEB_URL"; then
        optional_fail "dbus: deb download failed"; return 0
    fi
    if ! sha_ok "$deb" "$DBUS_DEB_SHA256"; then
        optional_fail "dbus: sha256 mismatch"; return 0
    fi
    if ! extract_deb "$deb" "$ext"; then
        optional_fail "dbus: deb extract failed"; return 0
    fi
    local f="$ext/data/data/com.termux/files/usr/lib/libdbus-1.so"
    if [ -f "$f" ]; then
        cp -f "$f" "$ASSETS/pulse/libdbus-1.so"
        report_align "$ASSETS/pulse/libdbus-1.so"
        log "  + assets/pulse/libdbus-1.so"
    else
        warn "  libdbus-1.so not found in deb (mapping uncertain)"
    fi
    warn "libdbus-1 runtime dep libexpat.so NOT staged (needed only if the host PulseAudio daemon ever reaches D-Bus)"
}

fetch_apk_tools() {
    # termux-main does not package apk-tools (verified against the aarch64
    # Packages index; only apkeep/apksigner/apktool exist, which are unrelated).
    # TawcrootAlpineSupport stages nativeLibraryDir/libapk.so for Alpine
    # guests but already logs a warning and degrades when it is absent.
    warn "apk-tools: no pinned binary source available (not in termux-main) — SKIP; Alpine guests fall back to TawcrootAlpineSupport's in-guest apk"
}

build_toybox
fetch_pulseaudio
fetch_pa_runtime_deps
fetch_dbus
fetch_apk_tools

# ── summary ──────────────────────────────────────────────────────────────────
log "── summary ──────────────────────────────────────────────────────"
log "jniLibs/arm64-v8a:"
( cd "$JNILIBS" && ls -la . | sed 's/^/  /' ) || true
log "assets:"
( cd "$ASSETS" && ls -la . | sed 's/^/  /' ) || true
[ -f "$JNILIBS/libtoybox.so" ] || die "REQUIRED libtoybox.so missing after run"
log "REQUIRED libtoybox.so present — OK"
log "note: libtawcroot.so (optional engine) is provided by scripts/build-tawcroot.sh, not by this script"
log "done"
