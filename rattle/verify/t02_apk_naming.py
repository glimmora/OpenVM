#!/usr/bin/env python3
"""t02_apk_naming — static contract assertions on android-release.yml.

Verifies (by exact-content and ordering assertions on the workflow file):
  * the release-asset naming template literally produces
    OpenVM_<version>_<abi>.apk for arm64-v8a and universal
    (with the `-debugsigned` suffix only for the no-secrets fallback);
  * versionName logic: v* tag -> tag name minus leading "v"; rolling builds ->
    "<latest v* tag>.<commits ahead of that tag>" (never below the newest tag,
    with "1.0.<commit count>" only as the no-tags bootstrap fallback), plus a
    fail-fast guard that refuses a tag release older than the rolling release;
  * the REQUIRED-native-engines gate and the apksigner signature gate both
    run BEFORE any publish/upload step, in that order;
  * the rolling "latest" prerelease is deleted (+ tag cleanup) and recreated;
  * foreign-asset guard: an existing release carrying non-APK assets
    (e.g. container-image *.tar.gz) is left untouched.
"""

import os
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

WORKFLOW = ".github/workflows/android-release.yml"

# (description, exact substring that must appear in the workflow file)
REQUIRED_SUBSTRINGS = [
    ("exact asset-name template OpenVM_${VERSION_NAME}_${abi}${SUFFIX}.apk",
     'dest="$STAGE/OpenVM_${VERSION_NAME}_${abi}${SUFFIX}.apk"'),
    ("fork fallback suffix appended after the ABI",
     'SUFFIX="-debugsigned"'),
    ("fork fallback only when signing secrets are absent",
     'if [ "${{ steps.ks.outputs.signed }}" != "true" ]; then'),
    ("universal APK keeps the literal abi name",
     '*universal*) abi="universal" ;;'),
    ("arm64-v8a APK keeps the literal abi name",
     '*arm64-v8a*) abi="arm64-v8a" ;;'),
    ("v* tag -> versionName = tag name minus leading v",
     'VERSION_NAME="${GITHUB_REF_NAME#v}"'),
    ("rolling versionName = latest v* tag + commits ahead (never below the tag)",
     'VERSION_NAME="${LATEST_BASE}.${AHEAD}"'),
    ("latest v* tag selected by version sort",
     "LATEST_TAG=\"$(git tag -l 'v*' --sort=-v:refname | head -n1 || true)\""),
    ("no-tags bootstrap fallback keeps 1.0.<commit count>",
     'VERSION_NAME="1.0.$VERSION_CODE"'),
    ("fail-fast guard: a tag release below the rolling versionCode is refused",
     "if [ -n \"${ROLLING_VC:-}\" ] && [ \"$VERSION_CODE\" -lt \"$ROLLING_VC\" ]; then"),
    ("downgrade guard reads the rolling release notes via gh",
     "gh release view latest --json body --jq '.body'"),
    ("versionCode = git commit count",
     "VERSION_CODE=$(git rev-list --count HEAD)"),
    ("sha256 checksums generated for the renamed assets",
     "sha256sum OpenVM_*.apk > checksums.txt"),
    ("apksigner gate step present",
     '"Verify APK signatures with apksigner before publishing"'),
    ("apksigner verifies the staged/renamed files (exactly what is uploaded)",
     'for apk in "$STAGE"/OpenVM_*.apk; do'),
    ("publish step present",
     "\"Publish release (v* tag -> official; otherwise rolling 'latest' prerelease)\""),
    ("rolling prerelease is deleted including its tag",
     'gh release delete "$TAG" --yes --cleanup-tag'),
    ("foreign-asset guard (image releases left untouched)",
     "FOREIGN_ASSETS="),
    ("foreign-asset guard only spares this publisher's own APK assets",
     'test("^OpenVM[-_].*[.]apk$")'),
    ("REQUIRED native engines verified inside every release APK",
     '"Verify REQUIRED native engines inside the release APKs (missing = fail)"'),
    ("collect/rename step present",
     '"Collect + rename APKs -> OpenVM_<version>_<abi>.apk (exact asset naming)"'),
    ("published assets are the renamed OpenVM_*.apk files",
     'gh release upload "$TAG" "$STAGE"/OpenVM_*.apk "$STAGE"/checksums.txt --clobber'),
]

# (early step name, early marker, late step name, late marker) — in file order.
ORDER_CHAIN = [
    ("REQUIRED-engines gate",
     '"Verify REQUIRED native engines inside the release APKs (missing = fail)"',
     "collect/rename step",
     '"Collect + rename APKs -> OpenVM_<version>_<abi>.apk (exact asset naming)"'),
    ("collect/rename step",
     '"Collect + rename APKs -> OpenVM_<version>_<abi>.apk (exact asset naming)"',
     "apksigner gate",
     '"Verify APK signatures with apksigner before publishing"'),
    ("apksigner gate",
     '"Verify APK signatures with apksigner before publishing"',
     "publish step",
     "\"Publish release (v* tag -> official; otherwise rolling 'latest' prerelease)\""),
]


def main():
    if not os.path.isfile(os.path.join(_common.ROOT, WORKFLOW)):
        print(f"t02_apk_naming: FAIL — {WORKFLOW} not found")
        return 1
    text = _common.read_text(WORKFLOW)

    failures = []
    for description, needle in REQUIRED_SUBSTRINGS:
        if needle in text:
            print(f"  ok: {description}")
        else:
            failures.append(description)
            print(f"  MISSING: {description}  [expected substring: {needle!r}]")

    for early_name, early, late_name, late in ORDER_CHAIN:
        i, j = text.find(early), text.find(late)
        if i == -1 or j == -1:
            continue  # already reported as MISSING above
        if i < j:
            print(f"  ok: {early_name} runs before {late_name}")
        else:
            failures.append(f"{early_name} must run before {late_name}")
            print(f"  ORDER VIOLATION: {early_name} must run before {late_name}")

    if failures:
        print(f"t02_apk_naming: FAIL — {len(failures)} contract assertion(s) broken")
        return 1
    print("t02_apk_naming: PASS — asset naming, gates and publish order honor the contract")
    return 0


if __name__ == "__main__":
    sys.exit(main())
