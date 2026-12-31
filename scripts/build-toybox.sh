#!/usr/bin/env bash
# OpenVM — build toybox (REQUIRED) into jniLibs as libtoybox.so.
#
# Why build from source: Termux does NOT publish a `toybox` .deb in termux-main
# (checked dists/stable/main/binary-aarch64 — only dbus/pulseaudio/libtalloc),
# so we cross-build toybox's official android config with the NDK.
#
# Pin: toybox 0.8.15 (latest release tag on the landley.net GitHub mirror)
#   tag 0.8.15 -> commit a57b091d05ec366dcd4dd737784c03761cb6a4b1 (2026-10-02)
#
# The app (ExtractionUtils / RestoreArchiveOps / ContainerRestoreEngine)
# invokes the staged binary via multicall: argv[0]="toybox" with argv[1] being
# the applet — used applets verified in the Android config below:
#   tar (with -z/--exclude/-C), gzip -dc, xzcat, find, chmod, ln, cp, mv, rm.
# `xzcat` is NOT part of toybox's android_miniconfig, so we extend it — the
# app's .tar.xz restore path calls the xzcat applet directly.
#
# Output: <out>/libtoybox.so (arm64 PIE executable; jniLibs requires lib*.so
# naming — established repo convention; AGP extracts it executable).
#
# REQUIRED component: any failure exits non-zero (no --allow-missing here).
# Idempotent: reuses the pinned clone; re-verifies the commit every run.
#
# Usage:
#   scripts/build-toybox.sh [--ndk <path>] [--out <dir>] [--work <dir>] [--api <level>]
#     --ndk   NDK root (default: $ANDROID_NDK_HOME, auto-detected from $ANDROID_HOME)
#     --out   output dir (default: <repo>/app/src/main/jniLibs/arm64-v8a)
#     --work  build workspace (default: <repo>/.native-build)
#     --api   Android API for the clang wrapper (default: 34)

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

TOYBOX_REPO="https://github.com/landley/toybox.git"
TOYBOX_TAG="0.8.15"
TOYBOX_COMMIT="a57b091d05ec366dcd4dd737784c03761cb6a4b1" # tag 0.8.15

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK:-}}"
OUT_DIR="$REPO_DIR/app/src/main/jniLibs/arm64-v8a"
WORK_DIR="$REPO_DIR/.native-build"
API=34

log()  { printf '[toybox] %s\n' "$*"; }
die()  { printf '[toybox] ERROR: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --ndk) NDK="${2:?}"; shift 2 ;;
        --ndk=*) NDK="${1#*=}"; shift ;;
        --out) OUT_DIR="${2:?}"; shift 2 ;;
        --out=*) OUT_DIR="${1#*=}"; shift ;;
        --work) WORK_DIR="${2:?}"; shift 2 ;;
        --work=*) WORK_DIR="${1#*=}"; shift ;;
        --api) API="${2:?}"; shift 2 ;;
        --api=*) API="${1#*=}"; shift ;;
        -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
    NDK="$ANDROID_HOME/ndk/$(ls -1 "$ANDROID_HOME/ndk" | sort -V | tail -1)"
    log "auto-detected NDK: $NDK"
fi
[ -n "$NDK" ] && [ -d "$NDK" ] || die "NDK not found. Pass --ndk <path> or set ANDROID_NDK_HOME."

case "$(uname -s)_$(uname -m)" in
    Linux_x86_64)   HOST_TAG=linux-x86_64 ;;
    Linux_aarch64)  HOST_TAG=linux-aarch64 ;;
    Darwin_*)       HOST_TAG=darwin-x86_64 ;;
    *)              die "unsupported build host: $(uname -s) $(uname -m)" ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
CC="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang"
STRIP="$TOOLCHAIN/bin/llvm-strip"
[ -x "$CC" ] || die "NDK clang wrapper not found: $CC"

command -v git  >/dev/null 2>&1 || die "git not found"
command -v make >/dev/null 2>&1 || die "make not found"
# toybox's kconfig front-end is compiled with the HOST C compiler.
command -v cc   >/dev/null 2>&1 || die "host cc not found (needed for toybox kconfig)"

# ─── pinned source ──────────────────────────────────────────────────────────
SRC="$WORK_DIR/toybox-$TOYBOX_TAG"
if [ ! -d "$SRC/.git" ]; then
    log "cloning $TOYBOX_REPO (tag $TOYBOX_TAG) into $WORK_DIR"
    mkdir -p "$WORK_DIR"
    git clone --quiet "$TOYBOX_REPO" "$SRC"
fi
git -C "$SRC" fetch --quiet --tags origin || true
git -C "$SRC" checkout --quiet "$TOYBOX_TAG"
GIT_SHA="$(git -C "$SRC" rev-parse HEAD)"
[ "$GIT_SHA" = "$TOYBOX_COMMIT" ] || die "pinned toybox commit mismatch: got $GIT_SHA, expected $TOYBOX_COMMIT"
log "toybox @ $TOYBOX_TAG ($GIT_SHA)"

# ─── config: official android miniconfig + xzcat, SELinux off ────────────────
MINICONFIG="$WORK_DIR/openvm-toybox-miniconfig"
cp "$SRC/scripts/android_miniconfig" "$MINICONFIG"
# xzcat is used by ExtractionUtils.extractTarXz; absent from the stock
# android_miniconfig. (CONFIG_XZ does not exist in 0.8.15 — only CONFIG_XZCAT.)
grep -q '^CONFIG_XZCAT=y$' "$MINICONFIG" || printf 'CONFIG_XZCAT=y\n' >> "$MINICONFIG"
# The NDK sysroot ships none of the host libraries the stock android_miniconfig
# enables: selinux (lib/lsm.h → <selinux/selinux.h>), OpenSSL (lib/hash.c →
# <openssl/md5.h>), zlib (<zlib.h>), smack (<sys/smack.h>). toybox has built-in
# portable fallbacks for all of them — disable the optional system libs.
for flag in TOYBOX_SELINUX TOYBOX_SMACK TOYBOX_LIBCRYPTO TOYBOX_LIBZ; do
    sed -i -E "s/^CONFIG_${flag}=y$/# CONFIG_${flag} is not set/" "$MINICONFIG"
    grep -q "^# CONFIG_${flag} is not set" "$MINICONFIG" \
        || printf '# CONFIG_%s is not set\n' "$flag" >> "$MINICONFIG"
done
( cd "$SRC" && KCONFIG_ALLCONFIG="$MINICONFIG" scripts/genconfig.sh -n ) \
    || die "toybox genconfig failed"
# Belt & suspenders: genconfig may re-enable the flags via defaults — scrub the
# generated .config too before the build.
for flag in TOYBOX_SELINUX TOYBOX_SMACK TOYBOX_LIBCRYPTO TOYBOX_LIBZ; do
    sed -i -E "s/^CONFIG_${flag}=y$/# CONFIG_${flag} is not set/" "$SRC/.config"
done
grep -qE '^(CONFIG_TOYBOX_(SELINUX|SMACK|LIBCRYPTO|LIBZ))=y' "$SRC/.config" \
    && die "toybox config still requires host libs missing from the NDK" \
    || log "system-lib support disabled (selinux/smack/libcrypto/libz)"
for applet in TAR GZIP XZCAT FIND CHMOD LN CP MV RM CAT SED; do
    grep -q "^CONFIG_${applet}=y$" "$SRC/.config" \
        || die "toybox config is missing the $applet applet (app requires it)"
done

# ─── cross-compile ───────────────────────────────────────────────────────────
# scripts/make.sh reads CC/CFLAGS/LDFLAGS/STRIP from the environment (not from
# make command-line variables). 16 KB page alignment for Android 15+.
# OPTIMIZE/CFLAGS mirror toybox's release defaults.
log "building toybox (compiles ~200 applets — a few minutes)"
(
    cd "$SRC"
    export CC="$CC" HOSTCC=cc STRIP="$STRIP"
    export CFLAGS="-O2 -fomit-frame-pointer -fdata-sections -ffunction-sections"
    export LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,--gc-sections"
    make -j"$(nproc)" toybox
) || die "toybox build failed"

BIN="$SRC/toybox"
[ -f "$BIN" ] || die "toybox binary not produced"
log "built $(cksum "$BIN" | awk '{print $2}')-byte toybox"

# ─── stage + verify ──────────────────────────────────────────────────────────
mkdir -p "$OUT_DIR"
install -m 0755 "$BIN" "$OUT_DIR/libtoybox.so"

if command -v readelf >/dev/null 2>&1; then
    while read -r align_hex; do
        [ "$((align_hex))" -ge 16384 ] \
            || die "libtoybox.so PT_LOAD alignment < 16 KB (0x$(printf '%x' $((align_hex))))"
    done < <(readelf -lW "$OUT_DIR/libtoybox.so" | awk '$1=="LOAD" {print $NF}')
fi
log "staged $OUT_DIR/libtoybox.so"
log "applets available via multicall: tar, gzip, xzcat, find, chmod, …"
