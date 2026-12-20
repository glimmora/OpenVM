#!/usr/bin/env python3
"""t03_manifest_invariants — structural-only checks on manifest.json.

Prefers the distro-matrix owner's verifier when it exists
(scripts/distro-matrix/verify-manifest.py --offline) and falls back to
minimal inline structural checks otherwise, so the task is robust both
before and after that script lands on main.

Inline invariants (all offline, no network):
  * manifest.json parses as a JSON object with the expected top-level keys;
  * schema == 1; images is a non-empty list;
  * every image carries id/version/tag/filename/url/sha256/size_bytes/
    arch/distro/desktop;
  * ids are unique, non-empty, space-free;
  * sha256 is 64 lowercase hex chars; size_bytes is a positive int;
  * arch == aarch64; filename ends in .tar.gz and embeds arch + version;
  * tag == "v" + version; url is an https GitHub release-download URL for
    that tag (the exact asset the app's ContainerImageCatalog downloads).
"""

import json
import os
import re
import subprocess
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

MANIFEST = "manifest.json"
OWNER_VERIFIER = os.path.join(_common.ROOT, "scripts", "distro-matrix", "verify-manifest.py")

REQUIRED_TOP_KEYS = ("schema", "repo", "manifest_url", "images")
REQUIRED_IMAGE_KEYS = ("id", "version", "tag", "filename", "url", "sha256",
                       "size_bytes", "arch", "distro", "desktop")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


def run_owner_verifier():
    """Run the distro-matrix verifier with --offline; return (ok, detail).

    Exit code 2 is argparse's usage-error code: it means the owner script's
    CLI differs from what we assumed (e.g. no --offline flag yet). The
    caller then falls back to the inline checks instead of failing the task
    on a CLI mismatch. Any other non-zero exit is a genuine rejection.
    """
    variants = [
        [sys.executable, OWNER_VERIFIER, "--manifest",
         os.path.join(_common.ROOT, MANIFEST), "--offline"],
        [sys.executable, OWNER_VERIFIER, os.path.join(_common.ROOT, MANIFEST)],
    ]
    usage_errors = []
    for cmd in variants:
        try:
            proc = subprocess.run(cmd, cwd=_common.ROOT, capture_output=True,
                                  text=True, timeout=30)
        except (OSError, subprocess.TimeoutExpired) as exc:
            usage_errors.append(str(exc))
            continue
        detail = (proc.stdout + proc.stderr).strip()
        if proc.returncode == 0:
            return True, detail or "owner verifier exited 0"
        if proc.returncode == 2:
            # argparse usage error — try the next CLI variant
            usage_errors.append(detail or "exit 2")
            continue
        return False, detail or f"owner verifier exited {proc.returncode}"
    return None, "; ".join(usage_errors) or "owner verifier unusable"


def inline_checks():
    problems = []
    path = os.path.join(_common.ROOT, MANIFEST)
    if not os.path.isfile(path):
        return [f"{MANIFEST} not found"]
    try:
        with open(path, encoding="utf-8") as handle:
            manifest = json.load(handle)
    except (OSError, ValueError) as exc:
        return [f"{MANIFEST} does not parse as JSON: {exc}"]
    if not isinstance(manifest, dict):
        return [f"{MANIFEST} top level is {type(manifest).__name__}, expected object"]

    for key in REQUIRED_TOP_KEYS:
        if key not in manifest:
            problems.append(f"missing top-level key: {key}")
    if manifest.get("schema") != 1:
        problems.append(f"schema is {manifest.get('schema')!r}, expected 1")
    images = manifest.get("images")
    if not isinstance(images, list) or not images:
        return problems + ["images must be a non-empty list"]

    seen_ids = set()
    for image in images:
        if not isinstance(image, dict):
            problems.append("images[] entry is not an object")
            continue
        iid = image.get("id", "<no id>")
        for key in REQUIRED_IMAGE_KEYS:
            if key not in image:
                problems.append(f"{iid}: missing key {key}")
        if "id" in image:
            if image["id"] in seen_ids:
                problems.append(f"duplicate image id: {image['id']}")
            seen_ids.add(image["id"])
            if not image["id"] or " " in image["id"]:
                problems.append(f"{iid}: id must be non-empty and space-free")
        if not SHA256_RE.match(str(image.get("sha256", ""))):
            problems.append(f"{iid}: sha256 is not 64 lowercase hex chars")
        size = image.get("size_bytes")
        if not isinstance(size, int) or isinstance(size, bool) or size <= 0:
            problems.append(f"{iid}: size_bytes must be a positive integer")
        if image.get("arch") != "aarch64":
            problems.append(f"{iid}: arch is {image.get('arch')!r}, expected aarch64")
        version, tag = image.get("version"), image.get("tag")
        if not isinstance(version, str) or not version:
            problems.append(f"{iid}: version must be a non-empty string")
        if tag != "v" + str(version):
            problems.append(f"{iid}: tag {tag!r} != 'v' + version {version!r}")
        url, filename = image.get("url", ""), image.get("filename", "")
        if not url.startswith("https://"):
            problems.append(f"{iid}: url must be https")
        if tag and f"/releases/download/{tag}/" not in url:
            problems.append(f"{iid}: url is not a release-download URL for tag {tag}")
        if not filename.endswith(".tar.gz"):
            problems.append(f"{iid}: filename must end in .tar.gz")
        if ("aarch64" not in filename) or (str(version) not in filename):
            problems.append(f"{iid}: filename must embed arch and version")
    return problems


def main():
    if not os.path.isfile(os.path.join(_common.ROOT, MANIFEST)):
        print(f"t03_manifest_invariants: FAIL — {MANIFEST} not found")
        return 1

    verdict = None
    if os.path.isfile(OWNER_VERIFIER):
        verdict, detail = run_owner_verifier()
        for line in detail.splitlines():
            print(f"  {line}")
        if verdict is True:
            print("t03_manifest_invariants: PASS — owner verifier "
                  "(scripts/distro-matrix/verify-manifest.py --offline) accepted the manifest")
            return 0
        if verdict is False:
            print("t03_manifest_invariants: FAIL — owner verifier rejected the manifest")
            return 1
        print("  owner verifier CLI mismatch — falling back to inline structural checks")

    problems = inline_checks()
    if problems:
        for problem in problems:
            print(f"  violation: {problem}")
        print(f"t03_manifest_invariants: FAIL — {len(problems)} structural violation(s)")
        return 1
    print("t03_manifest_invariants: PASS — manifest.json is structurally sound (inline checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
