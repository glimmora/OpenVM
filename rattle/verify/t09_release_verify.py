#!/usr/bin/env python3
"""t09_release_verify — static contract assertions on the post-publish gate.

The post-publish APK validity gate must stay wired the way it was designed:
whatever refactors the workflow goes through later, these invariants hold:

  * release-verify.yml auto-chains on completed Android Release runs
    (GITHUB_TOKEN-published releases fire no `release` events — GitHub's
    recursive-run prevention — so workflow_run is the only reliable
    automatic trigger) and can be dispatched by hand for any tag;
  * the verify job runs scripts/verify-release-assets.sh against the
    downloaded release assets — the script is the single source of truth
    for the per-APK checks (naming, SHA-256, apksigner, aapt2, zip, ABI);
  * the install-test job delegates to scripts/emulator-install-test.sh.
    The android-emulator-runner executes its script block LINE BY LINE
    (each line its own /bin/sh -c), so multi-line logic must live in a
    script file — the workflow invokes it as one self-contained line;
  * scripts/emulator-install-test.sh accepts exactly one failure mode,
    INSTALL_FAILED_NO_MATCHING_ABIS (arm64-only APK on an x86_64 image);
    an unexpected install is a warning + uninstall, any other failure
    exits non-zero;
  * the workflow holds least-privilege permissions (contents: read).
"""

import os
import sys

WORKFLOW = ".github/workflows/release-verify.yml"
INSTALL_SCRIPT = "scripts/emulator-install-test.sh"

# (description, file, exact substring that must appear)
REQUIRED_SUBSTRINGS = [
    ("trigger: auto-chains on completed Android Release runs (GITHUB_TOKEN "
     "releases fire no `release` events — recursive-run prevention)",
     WORKFLOW, 'workflows: ["Android Release"]'),
    ("trigger: chains on completion (success gate lives at job level)",
     WORKFLOW, "types: [completed]"),
    ("trigger: manual dispatch for any tag",
     WORKFLOW, "workflow_dispatch:"),
    ("verify job runs the release-assets verifier script",
     WORKFLOW, "bash scripts/verify-release-assets.sh release-assets"),
    ("install test invokes the single-line emulator script",
     WORKFLOW, "bash scripts/emulator-install-test.sh"),
    ("emulator job reuses the repo-standard runner image (API 30 x86_64)",
     WORKFLOW, "api-level: '30'"),
    ("emulator job reuses the repo-standard headless options",
     WORKFLOW, "-no-window -gpu swiftshader_indirect -noaudio -no-boot-anim"),
    ("least privilege: read-only contents permission",
     WORKFLOW, "contents: read"),
    ("assets are downloaded with the exact user-facing files (clobber)",
     WORKFLOW, "--pattern 'OpenVM_*.apk' --pattern 'checksums.txt' --clobber"),
    ("install script: the ONLY accepted failure is the ABI filter",
     INSTALL_SCRIPT, "INSTALL_FAILED_NO_MATCHING_ABIS"),
    ("install script: unexpected installs are warned about and uninstalled",
     INSTALL_SCRIPT, "adb uninstall com.openvm"),
    ("install script: any other failure exits non-zero",
     INSTALL_SCRIPT, "exit 1"),
]


def main():
    failures = []
    texts = {}
    for path in (WORKFLOW, INSTALL_SCRIPT):
        if not os.path.isfile(path):
            print(f"t09_release_verify: FAIL — {path} is missing")
            return 1
        with open(path, encoding="utf-8") as handle:
            texts[path] = handle.read()

    for desc, path, needle in REQUIRED_SUBSTRINGS:
        if needle in texts[path]:
            print(f"  ok: {desc}")
        else:
            failures.append(f"{desc}  [{path}]")
            print(f"  MISSING: {desc}  [{path}, expected substring: {needle!r}]")

    if failures:
        print(f"t09_release_verify: FAIL — {len(failures)} contract assertion(s) broken")
        return 1
    print("t09_release_verify: PASS — workflow_run chain, verifier script, single-line "
          "emulator install assertion and least-privilege permissions all wired")
    return 0


if __name__ == "__main__":
    sys.exit(main())
