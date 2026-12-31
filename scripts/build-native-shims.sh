#!/usr/bin/env bash
# build-native-shims.sh — compile the three LD_PRELOAD shims (guest helpers)
# with the Android NDK clang for arm64.
#
# CI contract (called as):     bash scripts/build-native-shims.sh --out out/native
#   env: ANDROID_NDK_HOME or ANDROID_NDK must point at the NDK (28.x, host
#        linux x86_64). No other NDK location is assumed.
#   out: $OUT/assets/link_shim.so          (dpkg/apt hardlink shim,        REQUIRED)
#        $OUT/assets/openvm_uid_spoof.so   (pcmanfm "Root Instance" hider,  REQUIRED)
#        $OUT/assets/xbps_extract_shim.so  (Void xbps secure-flags dropper, REQUIRED)
#
# The .c sources document the build recipe themselves (native/*.c): they are
# LD_PRELOADed into *guest* binaries, so they are built with -nodefaultlibs —
# libc (bionic) headers are used, but open/read/write/dlsym stay UNDEFINED and
# bind against whatever libc the preloaded process already has. No -lc, no
# libdl, no libstdc++. See native/link_shim.c for the "never touch errno /
# never rename()" rationale.
#
# Idempotent: re-running overwrites the outputs atomically.
set -euo pipefail

SCRIPT_NAME="$(basename "$0")"
log()  { echo "[$SCRIPT_NAME] $*"; }
warn() { echo "[$SCRIPT_NAME] WARNING: $*" >&2; }
die()  { echo "[$SCRIPT_NAME] ERROR: $*" >&2; exit 1; }

usage() {
    cat <<EOF
Usage: bash scripts/$SCRIPT_NAME --out <dir>

  --out <dir>   output root (CI uses: --out out/native)
                shims land in <dir>/assets/
  -h | --help   this help

Requires: ANDROID_NDK_HOME or ANDROID_NDK env var (NDK 28.x, host linux x86_64).
Produces: <out>/assets/{link_shim,openvm_uid_spoof,xbps_extract_shim}.so
EOF
}

OUT=""
while [ $# -gt 0 ]; do
    case "$1" in
        --out)   [ $# -ge 2 ] || die "--out needs a value"; OUT="$2"; shift 2 ;;
        --out=*) OUT="${1#--out=}"; shift ;;
        -h|--help) usage; exit 0 ;;
        *) die "unknown argument: $1 (see --help)" ;;
    esac
done
[ -n "$OUT" ] || { usage >&2; die "--out is required"; }

# ── locate the NDK (only via the two documented env vars) ────────────────────
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}"
[ -n "$NDK" ] || die "neither ANDROID_NDK_HOME nor ANDROID_NDK is set"
[ -d "$NDK" ] || die "NDK dir not found: $NDK"
PREBUILT="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
if [ ! -d "$PREBUILT" ]; then
    # Tolerate other host tags (e.g. darwin-x86_64) without hardcoding them.
    alt="$(cd "$NDK/toolchains/llvm/prebuilt" 2>/dev/null && ls -1 | head -1 || true)"
    [ -n "$alt" ] || die "no NDK llvm prebuilt toolchain under $NDK/toolchains/llvm/prebuilt"
    PREBUILT="$NDK/toolchains/llvm/prebuilt/$alt"
fi

# The contract names the android34 wrapper; fall back to a neighbouring API
# level if the pin-named one is ever missing from the NDK.
CLANG=""
for api in 34 35 33 32 31; do
    cand="$PREBUILT/bin/aarch64-linux-android${api}-clang"
    if [ -x "$cand" ]; then CLANG="$cand"; break; fi
done
[ -n "$CLANG" ] || die "aarch64 NDK clang wrapper not found under $PREBUILT/bin"
log "NDK:   $NDK"
log "clang: $CLANG"
"$CLANG" --version | head -1 || true

# ── inputs / outputs ─────────────────────────────────────────────────────────
REPO="$(cd "$(dirname "$0")/.." && pwd)"
SRC_DIR="$REPO/native"
[ -f "$SRC_DIR/link_shim.c" ] || die "missing $SRC_DIR/link_shim.c"
[ -f "$SRC_DIR/openvm_uid_spoof.c" ] || die "missing $SRC_DIR/openvm_uid_spoof.c"
[ -f "$SRC_DIR/xbps_extract_shim.c" ] || die "missing $SRC_DIR/xbps_extract_shim.c"

ASSETS="$OUT/assets"
mkdir -p "$ASSETS"

# -Wl,-z,noexecstack is what NDK tooling expects for shipped libs (lint / PMD
# ELF_NOEXEC_STACK); everything else is mandated by the shim sources.
CFLAGS=(-shared -fPIC -O2 -nodefaultlibs
        -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
        -Wl,-z,noexecstack)

# Print the minimum PT_LOAD p_align of an ELF as a decimal number.
# Handles both readelf Align spellings ("0x4000" and "2**14"); empty if none.
# The `|| true` inside the braces matters: readelf(1) exits non-zero on a
# non-ELF input, and with set -e/pipefail an unchecked failure would abort
# the whole script instead of being reported as a warning below.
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

build_shim() {
    local src="$1" dst="$2" tmp
    tmp="$(mktemp "$ASSETS/.tmp.XXXXXX")"
    rm -f "$tmp"
    log "compiling $(basename "$src") -> ${dst#"$OUT"/}"
    "$CLANG" "${CFLAGS[@]}" -o "$tmp" "$src"
    mv -f "$tmp" "$dst"
    # Sanity: aarch64 ELF (best effort — CI hosts have file(1)).
    if command -v file >/dev/null 2>&1; then
        local desc
        desc="$(file -b "$dst")"
        case "$desc" in
            *"aarch64"*) log "  ok: $desc" ;;
            *) die "unexpected output format: $desc" ;;
        esac
    fi
    # Best-effort 16 KB alignment report (verify-apk-native.sh is the gate).
    if command -v readelf >/dev/null 2>&1; then
        local align
        align="$(elf_min_load_align "$dst")"
        if [ -n "$align" ]; then
            if [ "$align" -lt 16384 ]; then
                warn "$(basename "$dst"): LOAD p_align=$align (< 16384) — check linker flags"
            else
                log "  LOAD p_align=$align (>= 16 KB)"
            fi
        fi
    fi
}

build_shim "$SRC_DIR/link_shim.c"         "$ASSETS/link_shim.so"
build_shim "$SRC_DIR/openvm_uid_spoof.c"  "$ASSETS/openvm_uid_spoof.so"
build_shim "$SRC_DIR/xbps_extract_shim.c" "$ASSETS/xbps_extract_shim.so"

log "done — shims in $ASSETS:"
ls -la "$ASSETS"/*.so
