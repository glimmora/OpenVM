#!/usr/bin/env bash
# build-tawcroot.sh — build the OPTIONAL tawcroot engine (wmww/tawc, systrap)
# for arm64 and stage it as libtawcroot.so.
#
# CI contract (called as):  bash scripts/build-tawcroot.sh --out out/native --allow-missing
#   out: <out>/jniLibs/arm64-v8a/libtawcroot.so
#
# NOTE: tawcroot is a freestanding C program (tawcroot/Makefile), NOT a Rust
# crate — upstream builds it with the NDK clang directly, so this script uses
# make + the NDK (no rustup/cargo-ndk involved). Upstream's Makefile already
# links with -Wl,-z,max-page-size=16384 (16 KB page alignment) and post-checks
# the static-EXEC shape (fixed image base for the seccomp filter).
#
# Pinned revision (bump deliberately):
#   repo: https://github.com/wmww/tawc
#   rev:  30462e6943727d2d11e4a73044ead165ce9876a0   (verified via git ls-remote)
# Override with OPENVM_TAWC_REV=<sha> if needed for a security bump.
#
# Skip policy: tawcroot is OPTIONAL. With --allow-missing, any failure (no NDK,
# clone failure, build failure) is reported and the script EXITS 0 so the rest
# of the native pipeline continues; without it, failures are fatal.
set -euo pipefail

SCRIPT_NAME="$(basename "$0")"
log()  { echo "[$SCRIPT_NAME] $*"; }
warn() { echo "[$SCRIPT_NAME] WARNING: $*" >&2; }
die()  { echo "[$SCRIPT_NAME] ERROR: $*" >&2; exit 1; }

TAWC_URL="${OPENVM_TAWC_URL:-https://github.com/wmww/tawc.git}"
TAWC_REV="${OPENVM_TAWC_REV:-30462e6943727d2d11e4a73044ead165ce9876a0}"

usage() {
    cat <<EOF
Usage: bash scripts/$SCRIPT_NAME --out <dir> [--allow-missing]

  --out <dir>        output root (CI uses: --out out/native)
  --allow-missing    downgrades any failure to a warning + exit 0 (optional engine)
EOF
}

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

skip_or_die() {
    if [ "$ALLOW_MISSING" = "1" ]; then
        warn "$* — SKIP (--allow-missing; tawcroot is optional)"
        exit 0
    fi
    die "$*"
}

# ── NDK (only via the two documented env vars) ───────────────────────────────
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}"
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    skip_or_die "ANDROID_NDK_HOME/ANDROID_NDK not set or not a dir: ${NDK:-<unset>}"
fi
export ANDROID_NDK_HOME="$NDK"
# tawcroot's Makefile hardcodes the linux-x86_64 prebuilt path (NDK_BIN ?=),
# which matches the CI runner; verify it exists.
[ -d "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin" ] || {
    skip_or_die "NDK prebuilt toolchain dir missing under $NDK (expected linux-x86_64)"
}
command -v git  >/dev/null 2>&1 || skip_or_die "git not available"
command -v make >/dev/null 2>&1 || skip_or_die "make not available"

JNILIBS="$OUT/jniLibs/arm64-v8a"
mkdir -p "$JNILIBS"

WORK="$(mktemp -d)"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

# Print the minimum PT_LOAD p_align of an ELF as a decimal number.
# Handles both readelf Align spellings ("0x4000" and "2**14"); empty if none.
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
log "tawc @ ${TAWC_REV:0:12} (pinned)"
log "clone: $TAWC_URL"
if ! git init -q "$WORK/tawc" \
     || ! git -C "$WORK/tawc" remote add origin "$TAWC_URL" \
     || ! git -C "$WORK/tawc" fetch -q --depth 1 origin "$TAWC_REV" \
     || ! git -C "$WORK/tawc" checkout -q FETCH_HEAD; then
    # Fallback for servers that refuse want-by-SHA: fetch the default branch
    # and verify it matches the pin (HEAD == pin was verified at pin time).
    log "fetch-by-SHA failed; retrying default branch + pin verification"
    if ! git -C "$WORK/tawc" fetch -q --depth 1 origin HEAD \
         || ! git -C "$WORK/tawc" checkout -q FETCH_HEAD; then
        skip_or_die "failed to fetch $TAWC_URL at $TAWC_REV"
    fi
    got_rev="$(git -C "$WORK/tawc" rev-parse HEAD)"
    if [ "$got_rev" != "$TAWC_REV" ]; then
        skip_or_die "tawc default branch moved: HEAD $got_rev != pin $TAWC_REV (bump OPENVM_TAWC_REV deliberately)"
    fi
fi

# Build ONLY the production target (tests/testhost need extra deps).
BUILD_OUT="$WORK/build/tawcroot-aarch64"
log "make tawcroot (ABI=aarch64)"
if ! make -C "$WORK/tawc/tawcroot" -s --no-print-directory \
        -j"$(nproc)" \
        ABI=aarch64 \
        OUT="$BUILD_OUT" \
        tawcroot; then
    skip_or_die "tawcroot build failed"
fi

BIN="$BUILD_OUT/libtawcroot.so"
[ -f "$BIN" ] || skip_or_die "build finished but $BIN was not produced"

# Stage.
DST="$JNILIBS/libtawcroot.so"
cp -f "$BIN" "$DST"
chmod 755 "$DST"

# Sanity gates (upstream Makefile already asserts static EXEC near the fixed
# image base; re-assert arch + alignment here for the log).
if command -v file >/dev/null 2>&1; then
    desc="$(file -b "$DST")"
    case "$desc" in
        *"aarch64"*) log "format: $desc" ;;
        *) skip_or_die "unexpected format: $desc" ;;
    esac
fi
if command -v readelf >/dev/null 2>&1; then
    align="$(elf_min_load_align "$DST")"
    if [ -n "$align" ] && [ "$align" -lt 16384 ]; then
        skip_or_die "libtawcroot.so LOAD p_align=$align < 16384 (16 KB)"
    fi
    [ -n "$align" ] && log "LOAD p_align=$align (>= 16 KB)"
fi
log "staged $DST ($(stat -c %s "$DST") bytes)"
log "license: MIT (upstream tawc LICENSE; copy already shipped in app assets/licenses/tawcroot-LICENSE.txt)"
log "done"
