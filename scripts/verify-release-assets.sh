#!/usr/bin/env bash
# verify-release-assets.sh — prove the PUBLISHED release APKs are exactly what
# users should get: correctly named, checksummed, signed (v2/v3), parseable,
# ABI-pure and carrying the REQUIRED native engines.
#
# This is the post-publish half of the APK validity gate: android-release.yml
# verifies the artifacts it is about to upload (apksigner + verify-apk-native.sh
# on the staged files); this script re-verifies what actually landed on the
# GitHub Release — the exact bytes a user downloads — so a corrupted upload, a
# naming mix-up or an unsigned asset can never stay published silently.
#
# CI contract (called as):  bash scripts/verify-release-assets.sh <release-dir>
#   <release-dir>  directory holding OpenVM_*.apk (+ checksums.txt), as
#                  downloaded from the GitHub Release assets.
#
# Checks per APK (all hard failures):
#   1. file name matches ^OpenVM_<version>_(arm64-v8a|universal)(-debugsigned)?\.apk$
#   2. SHA-256 matches the checksums.txt entry (and every APK has an entry)
#   3. apksigner verify passes and at least one of v2/v3 is present; a
#      "-debugsigned" asset must carry the Android debug certificate and a
#      production asset must NOT
#   4. aapt2 dump badging parses; package com.openvm; versionName equals the
#      version in the file name; minSdk >= 26
#   5. zip CRC integrity (unzip -t)
#   6. ABI purity: native libs only under lib/arm64-v8a/
#   7. scripts/verify-apk-native.sh accepts it (REQUIRED engines + 16 KB ELF
#      alignment)
#
# Tool resolution: aapt2/apksigner come from $ANDROID_BUILD_TOOLS (a build-tools
# dir) when set, else from the first build-tools dir under $ANDROID_SDK_ROOT,
# else from PATH.
set -euo pipefail

SCRIPT_NAME="$(basename "$0")"
log()  { echo "[$SCRIPT_NAME] $*"; }
warn() { echo "[$SCRIPT_NAME] WARNING: $*" >&2; }
die()  { echo "[$SCRIPT_NAME] ERROR: $*" >&2; exit 1; }

usage() {
    cat <<EOF
Usage: bash scripts/$SCRIPT_NAME <release-dir>

Verifies every OpenVM_*.apk in <release-dir> against checksums.txt, then
checks signature (apksigner), manifest (aapt2), zip integrity, ABI purity
and REQUIRED native engines.
EOF
}

[ $# -eq 1 ] || { usage >&2; die "exactly one argument (the release dir) is required"; }
DIR="$1"
[ -d "$DIR" ] || die "release dir not found: $DIR"

command -v unzip >/dev/null 2>&1 || die "unzip not available"
command -v sha256sum >/dev/null 2>&1 || die "sha256sum not available"

# ── locate build-tools (aapt2, apksigner) ────────────────────────────────────
BT="${ANDROID_BUILD_TOOLS:-}"
if [ -z "$BT" ]; then
    SDK="${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}"
    BT="$(ls -1d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1 || true)"
fi
AAPT2="$(command -v aapt2 || true)"
APKSIGNER="$(command -v apksigner || true)"
if [ -n "$BT" ]; then
    [ -x "$AAPT2" ] || AAPT2="$BT/aapt2"
    [ -x "$APKSIGNER" ] || APKSIGNER="$BT/apksigner"
fi
[ -x "$AAPT2" ] || die "aapt2 not found (set ANDROID_BUILD_TOOLS or ANDROID_SDK_ROOT)"
[ -x "$APKSIGNER" ] || die "apksigner not found (set ANDROID_BUILD_TOOLS or ANDROID_SDK_ROOT)"
log "tools: aapt2=$AAPT2 apksigner=$APKSIGNER"

# ── collect assets ───────────────────────────────────────────────────────────
shopt -s nullglob
APKS=("$DIR"/OpenVM_*.apk)
[ "${#APKS[@]}" -gt 0 ] || die "no OpenVM_*.apk assets under $DIR"
SUMS="$DIR/checksums.txt"
[ -f "$SUMS" ] || die "checksums.txt not found under $DIR (every release must publish it)"

log "verifying ${#APKS[@]} APK asset(s): ${APKS[*]#$DIR/}"

fail=0
for apk in "${APKS[@]}"; do
    base="$(basename "$apk")"
    log ""
    log "=== $base ($(stat -c %s "$apk") bytes) ==="

    # 1. naming — OpenVM_<version>_<abi>[-debugsigned].apk
    if [[ "$base" =~ ^OpenVM_[0-9][0-9A-Za-z._-]*_(arm64-v8a|universal)(-debugsigned)?\.apk$ ]]; then
        ver="${base#OpenVM_}"; ver="${ver%_*}"
        abi_part="${base##*_}"; abi_part="${abi_part%.apk}"
        log "naming ok: version=$ver abi=$abi_part (OpenVM_<version>_<abi>.apk)"
    else
        warn "BAD NAME: $base (expected OpenVM_<version>_<abi>.apk)"
        fail=1
        continue
    fi

    # 2. sha256 against checksums.txt
    want="$(awk -v f="$base" '$2==f {print $1}' "$SUMS")"
    [ -n "$want" ] || { warn "no checksums.txt entry for $base"; fail=1; }
    got="$(sha256sum "$apk" | awk '{print $1}')"
    if [ "$want" = "$got" ]; then
        log "sha256 ok: $got"
    else
        warn "sha256 MISMATCH for $base: asset=$got checksums.txt=${want:-<missing>}"
        fail=1
    fi

    # 3. signature — must verify; v2 or v3 present; debug-cert policy
    if ! "$APKSIGNER" verify "$apk" 2>/dev/null; then
        warn "apksigner verify FAILED for $base — the asset is corrupt or unsigned"
        fail=1
        continue
    fi
    vout="$("$APKSIGNER" verify -v --print-certs "$apk" 2>/dev/null || true)"
    v2="$(grep -c 'Verified using v2 scheme.*: true' <<<"$vout" || true)"
    v3="$(grep -c 'Verified using v3 scheme.*: true' <<<"$vout" || true)"
    if [ "$v2" = "0" ] && [ "$v3" = "0" ]; then
        warn "$base verifies but has NEITHER v2 nor v3 (uninstallable on Android 11+)"
        fail=1
    else
        log "signature ok: v2=$v2 v3=$v3"
    fi
    # The DN line differs across apksigner versions ("Signer #1 certificate DN:"
    # up to build-tools 36, "Signer certificate DN:" style in 37+): accept any
    # line carrying a DN. An EMPTY extraction on a production asset is itself a
    # failure — the debug-cert policy must be provable, not assumed.
    cert="$(grep -im1 'dn:' <<<"$vout" | sed 's/^.*[Dd][Nn]: *//' || true)"
    case "$base" in
        *-debugsigned.apk)
            [[ "$cert" == *"Android Debug"* || "$cert" == *"CN=Android Debug"* ]] \
                || { warn "$base is marked -debugsigned but certificate is: $cert"; fail=1; }
            ;;
        *)
            if [ -z "$cert" ]; then
                warn "$base: could not extract the signer certificate DN (unknown apksigner output format) — cannot prove it is not the debug cert"
                fail=1
            elif [[ "$cert" == *"Android Debug"* ]]; then
                warn "$base is NOT marked -debugsigned but uses the Android debug certificate ($cert)"
                fail=1
            else
                log "certificate: $cert"
            fi
            ;;
    esac

    # 4. manifest — parseable, right package, version matches the file name.
    #    The SDK line label differs across aapt2 versions ("sdkVersion" up to
    #    build-tools 36, "minSdkVersion" in 37+): accept either spelling.
    badging="$("$AAPT2" dump badging "$apk" 2>/dev/null || true)"
    if [ -z "$badging" ]; then
        warn "aapt2 dump badging FAILED for $base (unparseable AndroidManifest/resources)"
        fail=1
        continue
    fi
    pkg="$(sed -n "s/^package: name='\([^']*\)'.*$/\1/p" <<<"$badging" | head -1)"
    vname="$(sed -n "s/.*versionName='\([^']*\)'.*$/\1/p" <<<"$badging" | head -1)"
    minsdk="$(sed -nE "s/^(sdkVersion|minSdkVersion):'([0-9]+)'.*$/\2/p" <<<"$badging" | head -1)"
    [ "$pkg" = "com.openvm" ] || { warn "$base: package is '$pkg' (expected com.openvm)"; fail=1; }
    [ "$vname" = "$ver" ] || { warn "$base: versionName '$vname' != file-name version '$ver'"; fail=1; }
    [ -n "$minsdk" ] && [ "$minsdk" -ge 26 ] || { warn "$base: minSdk '$minsdk' missing or < 26"; fail=1; }
    log "manifest ok: package=$pkg versionName=$vname minSdk=$minsdk"

    # 5. zip integrity (every entry's CRC)
    if unzip -t -qq "$apk" >/dev/null 2>&1; then
        log "zip integrity ok"
    else
        warn "zip CRC test FAILED for $base (corrupt archive)"
        fail=1
    fi

    # 6. ABI purity — only lib/arm64-v8a/ may ship native code
    bad_abis="$(unzip -l "$apk" 'lib/*' 2>/dev/null | awk '{print $4}' | grep '^lib/' | cut -d/ -f2 | sort -u | grep -v '^arm64-v8a$' || true)"
    if [ -n "$bad_abis" ]; then
        warn "$base ships non-arm64 native libs: $bad_abis (wasmdroid & arm64 devices reject/misrun other ABIs)"
        fail=1
    else
        log "ABI purity ok (lib/ only contains arm64-v8a)"
    fi

    # 7. REQUIRED native engines + 16 KB alignment (repo gate, reused)
    if bash "$(dirname "$0")/verify-apk-native.sh" "$apk" >/dev/null 2>&1; then
        log "native engines ok (REQUIRED present, 16 KB aligned)"
    else
        warn "verify-apk-native.sh FAILED for $base (see its output above when run directly)"
        bash "$(dirname "$0")/verify-apk-native.sh" "$apk" || true
        fail=1
    fi
done

# every checksums.txt entry must correspond to a present asset (no stale rows)
while read -r sha name; do
    [ -n "${name:-}" ] || continue
    case "$name" in
        OpenVM_*.apk) [ -f "$DIR/$name" ] || { warn "checksums.txt lists $name but the asset is missing"; fail=1; } ;;
    esac
done < "$SUMS"

log ""
if [ "$fail" = "0" ]; then
    log "OK — every published OpenVM APK asset is valid (name, checksum, signature, manifest, zip, ABI, engines)"
    exit 0
else
    die "one or more published APK assets are INVALID — see the WARNING lines above"
fi
