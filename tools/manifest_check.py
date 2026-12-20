#!/usr/bin/env python3
"""Structural validator for the OpenVM image catalog (manifest.json).

Complements `tools/catalog.py validate`: catalog.py checks the schema-level
rules (allowed distros/desktops, https, release-asset host, no .plbk); this
script pins the exact asset-naming contract every entry must satisfy:

  - required keys present and correctly typed
  - version is plain X.Y.Z and tag == "v" + version
  - filename == "openvm-<id>-aarch64-<version>.tar.gz"
  - url == "https://github.com/glimmora/OpenVM/releases/download/<tag>/<filename>"
  - sha256 is 64 lowercase hex chars and unique across the catalog
  - size_bytes > 0 and arch == "aarch64"
  - ids are unique

The same contract is enforced on the JVM side by
app/src/test/kotlin/com/openvm/ManifestImageInvariantsTest.kt; this script is
the no-toolchain check for catalog pushes.

Usage:
  python3 tools/manifest_check.py [path/to/manifest.json]
"""

import json
import re
import sys
from pathlib import Path

DEFAULT_MANIFEST = "manifest.json"
RELEASE_URL_PREFIX = "https://github.com/glimmora/OpenVM/releases/download/"
REQUIRED_KEYS = {
    "id": str,
    "version": str,
    "tag": str,
    "filename": str,
    "url": str,
    "sha256": str,
    "size_bytes": int,
    "arch": str,
    "distro": str,
    "desktop": str,
    "notes": str,
}
VERSION_RE = re.compile(r"^\d+\.\d+\.\d+$")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


def check_manifest(path: str) -> list:
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    errors = []
    images = data.get("images", [])
    if not isinstance(images, list):
        return [f"{path}: 'images' must be a list"]
    if data.get("schema") != 1:
        errors.append(f"{path}: schema must be 1, got {data.get('schema')!r}")

    seen_ids: dict = {}
    seen_sha: dict = {}
    for i, image in enumerate(images):
        where = f"{path}: images[{i}] ({image.get('id', '?')})"
        if not isinstance(image, dict):
            errors.append(f"{where}: entry must be a JSON object")
            continue
        for key, typ in REQUIRED_KEYS.items():
            if key not in image:
                errors.append(f"{where}: missing key '{key}'")
            elif not isinstance(image[key], typ) or isinstance(image[key], bool):
                errors.append(
                    f"{where}: key '{key}' must be {typ.__name__}, "
                    f"got {type(image[key]).__name__}"
                )
        id_ = str(image.get("id", ""))
        version = str(image.get("version", ""))
        tag = str(image.get("tag", ""))
        filename = str(image.get("filename", ""))
        url = str(image.get("url", ""))
        sha = str(image.get("sha256", ""))
        if not VERSION_RE.match(version):
            errors.append(f"{where}: version must look like 1.0.0, got {version!r}")
        if tag != f"v{version}":
            errors.append(f"{where}: tag {tag!r} must be 'v' + version ({version!r})")
        expected_filename = f"openvm-{id_}-aarch64-{version}.tar.gz"
        if filename != expected_filename:
            errors.append(f"{where}: filename {filename!r} must be {expected_filename!r}")
        expected_url = f"{RELEASE_URL_PREFIX}{tag}/{filename}"
        if url != expected_url:
            errors.append(f"{where}: url must be {expected_url!r}, got {url!r}")
        if not SHA256_RE.match(sha):
            errors.append(f"{where}: sha256 must be 64 lowercase hex chars, got {sha!r}")
        elif sha in seen_sha:
            errors.append(f"{where}: sha256 duplicates images[{seen_sha[sha]}]")
        else:
            seen_sha[sha] = i
        if not isinstance(image.get("size_bytes"), int) or image.get("size_bytes", 0) <= 0:
            errors.append(f"{where}: size_bytes must be a positive integer")
        if str(image.get("arch", "")) != "aarch64":
            errors.append(f"{where}: arch must be 'aarch64', got {image.get('arch')!r}")
        if id_ in seen_ids:
            errors.append(f"{where}: id duplicates images[{seen_ids[id_]}]")
        else:
            seen_ids[id_] = i
    return errors


def main() -> int:
    path = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_MANIFEST
    try:
        errors = check_manifest(path)
    except (OSError, json.JSONDecodeError) as e:
        print(f"ERROR {path}: {e}", file=sys.stderr)
        return 1
    for e in errors:
        print(f"ERROR {e}", file=sys.stderr)
    if errors:
        print(f"FAIL {path}: {len(errors)} error(s)", file=sys.stderr)
        return 1
    images = len(json.loads(Path(path).read_text(encoding="utf-8"))["images"])
    print(f"OK {path}: {images} images match the asset-naming contract")
    return 0


if __name__ == "__main__":
    sys.exit(main())
