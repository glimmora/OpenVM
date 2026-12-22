# t09_release_verify — post-publish APK gate stays wired

## What it verifies

`.github/workflows/release-verify.yml` — the workflow that re-verifies the
APKs users actually download from a GitHub Release — must keep its contract:

* triggers on `release: published` (so every rolling `latest` rebuild and
  every `v*` tag release is verified automatically) and on
  `workflow_dispatch` (manual re-verification of any tag);
* the verify job downloads the release assets with `gh release download`
  (`OpenVM_*.apk` + `checksums.txt`) and runs
  `scripts/verify-release-assets.sh` — the single source of truth for the
  per-APK checks: file naming, SHA-256 against checksums.txt, apksigner
  v2/v3 verification + debug-certificate policy, aapt2 manifest parse
  (package, versionName, minSdk), zip CRC integrity, arm64-v8a ABI purity
  and the REQUIRED native engines incl. 16 KB alignment;
* the install-test job installs the published arm64-v8a APK on the API 30
  x86_64 emulator and treats **exactly one** failure as success:
  `INSTALL_FAILED_NO_MATCHING_ABIS` — proof that Android's package manager
  parsed and verified the artifact and rejected it only on the ABI filter.
  Any other outcome fails the job;
* permissions stay least-privilege (`contents: read`).

## Pass criteria

All listed substrings are present in the workflow file. No allowlist
entries. Related: t02 (android-release.yml naming/gates), t08 (all
workflows parse as YAML).
