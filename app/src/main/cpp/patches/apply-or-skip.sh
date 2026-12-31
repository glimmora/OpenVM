#!/bin/sh
# apply-or-skip.sh — idempotent `git apply` for ExternalProject PATCH_COMMANDs.
#
# ExternalProject re-runs the patch step when the defining CMakeLists changes
# while the cloned source tree persists (incremental local builds, restored
# .cxx build-cache dirs). A bare `git apply` then fails with "patch does not
# apply" on the already-patched tree.
#
#   apply-or-skip.sh <source-dir> <patch-file>
#
#   - patch applies cleanly        -> apply it
#   - patch is already applied     -> verify with --reverse --check, exit 0
#   - anything else                -> hard error (real patch drift is NOT swallowed)
set -eu

dir=$1
patch=$2

if git -C "$dir" apply --check "$patch" 2>/dev/null; then
    git -C "$dir" apply "$patch"
    echo "applied: $(basename "$patch")"
    exit 0
fi

if git -C "$dir" apply --reverse --check "$patch" 2>/dev/null; then
    echo "already applied, skipping: $(basename "$patch")"
    exit 0
fi

echo "ERROR: patch does not apply cleanly: $patch" >&2
git -C "$dir" apply --check "$patch" 2>&1 | sed 's/^/  /' >&2 || true
exit 1
