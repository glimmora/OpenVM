#!/usr/bin/env python3
"""t09_release_verify — static contract assertions on release-verify.yml.

The post-publish APK validity gate must stay wired the way it was designed:
whatever refactors the workflow goes through later, these invariants hold:

  * it triggers on every published release (rolling "latest" included) and
    can be dispatched by hand for any tag;
  * the verify job runs scripts/verify-release-assets.sh against the
    downloaded release assets — the script is the single source of truth
    for the per-APK checks (naming, SHA-256, apksigner, aapt2, zip, ABI);
  * the install-test job runs on the emulator and accepts exactly one
    failure mode, INSTALL_FAILED_NO_MATCHING_ABIS (arm64-only APK on an
    x86_64 image); any other failure must fail the job;
  * the workflow holds least-privilege permissions (contents: read).
"""

import os
import sys

WORKFLOW = ".github/workflows/release-verify.yml"

REQUIRED_SUBSTRINGS = [
    ("trigger: auto-chains on completed Android Release runs (GITHUB_TOKEN "
     "releases fire no `release` events — recursive-run prevention)",
     'workflows: ["Android Release"]'),
    ("trigger: chains on completion (success gate lives at job level)",
     "types: [completed]"),
    ("trigger: manual dispatch for any tag",
     "workflow_dispatch:"),
    ("verify job runs the release-assets verifier script",
     "bash scripts/verify-release-assets.sh release-assets"),
    ("install test expects exactly the ABI-filter rejection",
     "INSTALL_FAILED_NO_MATCHING_ABIS"),
    ("emulator job reuses the repo-standard runner image (API 30 x86_64)",
     "api-level: '30'"),
    ("emulator job reuses the repo-standard headless options",
     "-no-window -gpu swiftshader_indirect -noaudio -no-boot-anim"),
    ("least privilege: read-only contents permission",
     "contents: read"),
    ("assets are downloaded with the exact user-facing files (clobber)",
     "--pattern 'OpenVM_*.apk' --pattern 'checksums.txt' --clobber"),
]


def main():
    failures = []
    if not os.path.isfile(WORKFLOW):
        print(f"t09_release_verify: FAIL — {WORKFLOW} is missing")
        return 1
    with open(WORKFLOW, encoding="utf-8") as handle:
        text = handle.read()

    for desc, needle in REQUIRED_SUBSTRINGS:
        if needle in text:
            print(f"  ok: {desc}")
        else:
            failures.append(f"{desc}  [expected substring: {needle!r}]")
            print(f"  MISSING: {desc}  [expected substring: {needle!r}]")

    if failures:
        print(f"t09_release_verify: FAIL — {len(failures)} contract assertion(s) broken")
        return 1
    print("t09_release_verify: PASS — workflow_run chain, verifier script, ABI-only install "
          "expectation and least-privilege permissions all wired")
    return 0


if __name__ == "__main__":
    sys.exit(main())
