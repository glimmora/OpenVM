#!/usr/bin/env bash
# emulator-install-test.sh — install the published release APK on the emulator
# and assert that the ONLY rejection reason is the ABI filter.
#
# Why a script file: the android-emulator-runner action executes its `script:`
# block LINE BY LINE (each line as its own /bin/sh -c), so shell variables and
# multi-line constructs do not survive. The workflow therefore calls this file
# as a single self-contained line:  bash scripts/emulator-install-test.sh <apk>
#
# CI contract:
#   bash scripts/emulator-install-test.sh <path-to-published.apk>
#     exit 0  install failed with INSTALL_FAILED_NO_MATCHING_ABIS — the APK
#             parsed and verified; only the emulator's ABI differs (arm64
#             devices and wasmdroid, which runs LineageOS on arm64-v8a,
#             match the ABI and install the package fully);
#     exit 0  (warning) the APK unexpectedly INSTALLED (ABI filter did not
#             trigger; native libs were not exercised) — not an artifact
#             defect, so the test uninstalls and passes;
#     exit 1  any other install outcome (parse failure, signature failure,
#             storage error, adb trouble) — the artifact may be invalid.
#
# Requires adb on PATH and a booted emulator (provided by the emulator runner).
set -uo pipefail

SCRIPT_NAME="$(basename "$0")"

if [ $# -ne 1 ] || [ ! -f "$1" ]; then
    echo "[$SCRIPT_NAME] usage: bash scripts/$SCRIPT_NAME <path.apk> (file must exist)" >&2
    exit 1
fi
APK="$1"

echo "=== adb install -r $APK ==="
# Never let adb's non-zero exit abort the script: the failure TEXT is the
# verdict we are asserting on.
OUT="$(adb install -r "$APK" 2>&1 || true)"
echo "$OUT"

case "$OUT" in
    *"INSTALL_FAILED_NO_MATCHING_ABIS"*)
        echo "[$SCRIPT_NAME] OK — the APK is structurally valid; only the emulator's ABI differs (arm64 devices and wasmdroid install it fully)."
        exit 0
        ;;
    Success*)
        echo "::warning::[$SCRIPT_NAME] the arm64 APK unexpectedly INSTALLED on x86_64 (no native libs were exercised) — uninstalling."
        adb uninstall com.openvm || true
        exit 0
        ;;
    *)
        echo "::error::[$SCRIPT_NAME] unexpected install failure — the artifact may be invalid:"
        echo "$OUT"
        adb shell getprop ro.build.version.release || true
        exit 1
        ;;
esac
