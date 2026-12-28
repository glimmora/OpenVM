#!/usr/bin/env bash
# verify-apk-native.sh — gate: prove a built APK carries the native runtime
# engines (REQUIRED) and report OPTIONAL ones.
#
# CI contract (called as):  bash scripts/verify-apk-native.sh <path.apk>
#   exit 1 when any REQUIRED entry is missing:
#     lib/arm64-v8a/libproot.so          classic proot runtime (CMake/ExternalProject)
#     lib/arm64-v8a/libprootloader.so    proot guest ELF loader
#     lib/arm64-v8a/libtoybox.so         host toolbox (fetch-native-deps.sh)
#     assets/link_shim.so                dpkg hardlink shim (build-native-shims.sh)
#     assets/openvm_uid_spoof.so         GUI uid-spoof shim
#     assets/xbps_extract_shim.so        Void xbps shim
#   OPTIONAL entries missing only produce a WARNING:
#     lib/arm64-v8a/{libtawcroot.so, libpulseaudio_exec.so, libpulse.so,
#                     libpulsecore-17.0.so, libapk.so, libdbus-1.so,
#                     libprotocol-native.so, libtalloc.so.2 (see note below)}
#     assets/{module-native-protocol-tcp.so, module-aaudio-sink.so}
#
# DT_NEEDED gate (readelf): every lib/arm64-v8a/*.so shipped in the APK must
# only depend on Android system (bionic) libraries or on another lib/arm64-v8a
# entry in the SAME APK. A dangling DT_NEEDED is an on-device guarantee that
# the engine dies with `CANNOT LINK EXECUTABLE … library "X" is needed by
# main executable and not found` — this exact bug shipped as v1.6.0
# (libproot.so needed libtalloc.so.2; AGP only packages lib*.so names, so the
# versioned soname was silently dropped from the APK). proot now links talloc
# STATICALLY (app/src/main/cpp/CMakeLists.txt, make-talloc-static.sh), and the
# host PulseAudio daemon stages its full readelf-verified dependency closure
# (scripts/fetch-native-deps.sh, PA_RUNTIME_DEPS).
#
# 16 KB page alignment: when readelf(1) is available, every REQUIRED native
# entry is extracted and its ELF PT_LOAD p_align must be >= 16384 (0x4000) —
# Android 15+ 16 KB page-size compliance (values such as 0x4000 or 0x10000
# both pass; smaller fails). OPTIONAL libs are only reported when unaligned.
set -euo pipefail

SCRIPT_NAME="$(basename "$0")"
log()  { echo "[$SCRIPT_NAME] $*"; }
warn() { echo "[$SCRIPT_NAME] WARNING: $*" >&2; }
die()  { echo "[$SCRIPT_NAME] ERROR: $*" >&2; exit 1; }

usage() {
    cat <<EOF
Usage: bash scripts/$SCRIPT_NAME <path.apk>

Verifies REQUIRED native engines (hard fail) and OPTIONAL ones (warning),
plus 16 KB ELF LOAD alignment for REQUIRED libs and a dangling-DT_NEEDED
gate for every shipped lib/arm64-v8a/*.so when readelf is available.
EOF
}

[ $# -eq 1 ] || { usage >&2; die "exactly one argument (the APK) is required"; }
APK="$1"
[ -f "$APK" ] || die "APK not found: $APK"
command -v unzip >/dev/null 2>&1 || die "unzip not available"

REQUIRED=(
    "lib/arm64-v8a/libproot.so"
    "lib/arm64-v8a/libprootloader.so"
    "lib/arm64-v8a/libtoybox.so"
    "assets/link_shim.so"
    "assets/openvm_uid_spoof.so"
    "assets/xbps_extract_shim.so"
)
OPTIONAL=(
    "lib/arm64-v8a/libtawcroot.so"
    "lib/arm64-v8a/libapk.so"
    # The PulseAudio stack ships under assets/pulse/ and is runtime-extracted
    # by HostPulseAudioServer (a 5.6 MB lib/ set made installd's install-time
    # extraction time out — INSTALL_FAILED_INTERNAL_ERROR, res=-110).
    "assets/pulse/libpulseaudio_exec.so"
    "assets/pulse/libprotocol-native.so"
    "assets/pulse/libpulse.so"
    "assets/pulse/libpulsecommon-17.0.so"
    "assets/pulse/libpulsecore-17.0.so"
    "assets/pulse/libdbus-1.so"
    "assets/pulse/libltdl.so"
    "assets/pulse/libiconv.so"
    "assets/pulse/libsndfile.so"
    "assets/pulse/libsoxr.so"
    "assets/pulse/libspeexdsp.so"
    "assets/pulse/libFLAC.so"
    "assets/pulse/libogg.so"
    "assets/pulse/libopus.so"
    "assets/pulse/libvorbis.so"
    "assets/pulse/libvorbisenc.so"
    "assets/pulse/libmp3lame.so"
    "assets/pulse/libmpg123.so"
    "assets/pulse/libandroid-execinfo.so"
    "assets/pulse/module-native-protocol-tcp.so"
    "assets/pulse/module-aaudio-sink.so"
)

# Android system (bionic/NDK) libs a shipped ELF may depend on without the
# APK carrying them.
BIONIC_LIBS=(
    "libc.so"
    "libm.so"
    "libdl.so"
    "librt.so"
    "liblog.so"
    "libz.so"
    "libandroid.so"
    "libEGL.so"
    "libGLESv1_CM.so"
    "libGLESv2.so"
    "libGLESv3.so"
    "libOpenSLES.so"
    "libAAudio.so"
    "libaaudio.so"
    "libmediandk.so"
    "libnativewindow.so"
    "libbinder_ndk.so"
    "libjnigraphics.so"
    "libstdc++.so"
    "libc++_shared.so"
)

# Print the minimum PT_LOAD p_align of an ELF as a decimal number.
# Handles both readelf Align spellings ("0x4000" and "2**14"); empty if none.
# The `|| true` inside the braces matters: readelf(1) exits non-zero on a
# non-ELF input and, with set -e/pipefail, an unchecked failure here would
# abort the whole script instead of being reported below.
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

# ── presence ─────────────────────────────────────────────────────────────────
log "APK: $APK ($(stat -c %s "$APK") bytes)"
missing_required=0
for entry in "${REQUIRED[@]}"; do
    if unzip -l "$APK" "$entry" | grep -q "$entry"; then
        log "REQUIRED ok:     $entry"
    else
        warn "REQUIRED MISSING: $entry"
        missing_required=1
    fi
done
for entry in "${OPTIONAL[@]}"; do
    if unzip -l "$APK" "$entry" | grep -q "$entry"; then
        log "optional ok:     $entry"
    else
        warn "optional missing: $entry (app degrades this feature gracefully)"
    fi
done
[ "$missing_required" = "0" ] || die "APK is missing REQUIRED native engines (see above)"

# ── 16 KB alignment (best effort but authoritative for REQUIRED libs) ───────
if command -v readelf >/dev/null 2>&1; then
    TMP="$(mktemp -d)"
    trap 'rm -rf "$TMP"' EXIT
    unzip -o -q "$APK" "${REQUIRED[@]}" -d "$TMP" 2>/dev/null || true
    align_fail=0
    for entry in "${REQUIRED[@]}"; do
        f="$TMP/$entry"
        [ -f "$f" ] || continue
        align="$(elf_min_load_align "$f")"
        if [ -z "$align" ]; then
            warn "$entry: not a parseable ELF (no LOAD segments) — REQUIRED entry is corrupt or a placeholder"
            align_fail=1
        elif [ "$align" -lt 16384 ]; then
            warn "$entry: LOAD p_align=$align < 16384 (16 KB page-size violation)"
            align_fail=1
        else
            log "align ok: $entry (LOAD p_align=$align)"
        fi
    done
    # OPTIONAL libs: report only, never fail the build on them.
    unzip -o -q "$APK" "${OPTIONAL[@]}" -d "$TMP" 2>/dev/null || true
    for entry in "${OPTIONAL[@]}"; do
        f="$TMP/$entry"
        [ -f "$f" ] || continue
        align="$(elf_min_load_align "$f")"
        if [ -n "$align" ] && [ "$align" -lt 16384 ]; then
            warn "$entry: LOAD p_align=$align < 16384 (informational, optional component)"
        fi
    done
    [ "$align_fail" = "0" ] || die "REQUIRED native libs failed the 16 KB alignment gate"

    # ── dangling DT_NEEDED gate ────────────────────────────────────────────
    # Every lib/arm64-v8a/*.so actually shipped in the APK must resolve each
    # DT_NEEDED entry either to a bionic system lib or to another lib shipped
    # in the SAME APK. Guest-side shims under assets/ are excluded (they load
    # inside the rootfs against the guest's glibc, not the host linker).
    dangling_fail=0
    shipped_libs="$TMP/all-libs"
    mkdir -p "$shipped_libs"
    unzip -o -q "$APK" "lib/arm64-v8a/*" -d "$shipped_libs" 2>/dev/null || true
    for f in "$shipped_libs"/lib/arm64-v8a/*.so; do
        [ -f "$f" ] || continue
        lib="$(basename "$f")"
        while read -r needed; do
            [ -n "$needed" ] || continue
            ok=0
            for b in "${BIONIC_LIBS[@]}"; do
                [ "$needed" = "$b" ] && { ok=1; break; }
            done
            [ "$ok" = "1" ] && continue
            if [ -f "$shipped_libs/lib/arm64-v8a/$needed" ]; then
                continue
            fi
            warn "DANGLING DT_NEEDED: $lib needs \"$needed\" — not in the APK and not a bionic system lib (this engine dies with CANNOT LINK EXECUTABLE on-device)"
            dangling_fail=1
        done < <(readelf -d "$f" 2>/dev/null | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p')
    done
    [ "$dangling_fail" = "0" ] || die "APK ships native libs with dangling DT_NEEDED entries (see above)"
    log "DT_NEEDED gate ok: every shipped lib/arm64-v8a/*.so resolves its dependencies (in-APK or bionic)"
else
    warn "readelf not available — 16 KB alignment and DT_NEEDED resolution NOT verified (install binutils on the runner)"
fi

log "OK — all REQUIRED native engines present"
exit 0
