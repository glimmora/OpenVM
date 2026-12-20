#!/usr/bin/env python3
"""Public catalog helper for the OpenVM image pipeline.

Reads/writes the repo-root manifest.json consumed by the Android app
(app/src/main/kotlin/com/openvm/ContainerImageCatalog.kt). The catalog is
100% public: every image is an unencrypted .tar.gz hosted on a
github.com/glimmora/OpenVM release. There are no .plbk / encrypted_* fields.

JSON schema (must match what the app's parse() reads):
  root:  schema, updated_at, latest, repo, manifest_url,
         hidden_distros[], hidden_combos[], images[]
  image: id, version, tag, filename, url, sha256, size_bytes,
         arch, distro, desktop, notes
"""

import argparse
import json
import re
import sys
from datetime import datetime, timezone
from pathlib import Path

DEFAULT_REPO = "glimmora/OpenVM"
DEFAULT_MANIFEST_URL = f"https://raw.githubusercontent.com/{DEFAULT_REPO}/main/manifest.json"
RELEASE_URL_PREFIX = f"https://github.com/{DEFAULT_REPO}/releases/download/"
ALLOWED_DISTROS = {
    "ubuntu", "debian", "kali", "alpine", "archlinux",
    "fedora", "artix", "void", "opensuse",
    # v2 catalog expansion (2026-12): rolling/enterprise additions.
    "manjaro", "opensuse-tumbleweed", "rocky", "alma", "parrot", "gentoo",
    # v3 catalog expansion (2026-12): all ship the minimal variant; trisquel,
    # pardus and deepin also get best-effort xfce (apt layout).
    "oracle", "trisquel", "pardus", "deepin", "chimera", "adelie",
    "amazonlinux", "openeuler", "nixos",
    # v4 catalog expansion (2026-12): minimal-only additions with official
    # anonymous arm64 container images (centos stream10, Red Hat UBI 10,
    # Mageia 10, ALT p11).
    "centos", "ubi", "mageia", "alt",
    # v5 catalog expansion (2026-12): devuan excalibur (LXC image server
    # rootfs), anolis 23.5, azure linux 4, wolfi-base, photon 5.0,
    # openkylin 3.0, aosc container, tencentos 4.6-minimal — all minimal-only v1.
    "devuan", "anolis", "azurelinux", "wolfi", "photon", "openkylin", "aosc",
    "tencentos",
    # v6 catalog expansion (2026-12): guix 1.5.0 (GNU binary tarball, store
    # skeleton), slackware aarch64 current minirootfs, openwrt 25.12 armsr
    # rootfs, nixos-full = the real NixOS 26.11 "Zokor" containerTarball —
    # all minimal-only v1.
    "guix", "slackware", "openwrt", "nixos-full",
}
ALLOWED_DESKTOPS = {
    "xfce", "mate", "lxqt", "kde", "cinnamon", "icewm", "i3", "openbox", "lxde",
    # "minimal" = terminal-only base image (no desktop environment installed).
    "minimal",
}
IMAGE_KEYS = [
    "id", "version", "tag", "filename", "url", "sha256",
    "size_bytes", "arch", "distro", "desktop", "notes",
]
SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")


def now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def load_manifest(path: str) -> dict:
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise SystemExit(f"{path}: manifest root must be a JSON object")
    return data


def save_manifest(path: str, data: dict) -> None:
    # Canonical key order + trailing newline; missing root keys get defaults.
    defaults = {
        "schema": 1,
        "latest": "",
        "repo": DEFAULT_REPO,
        "manifest_url": DEFAULT_MANIFEST_URL,
        "hidden_distros": [],
        "hidden_combos": [],
        "images": [],
    }
    merged = {**defaults, **data}
    merged["updated_at"] = data.get("updated_at") or now_iso()
    Path(path).write_text(json.dumps(merged, indent=2) + "\n", encoding="utf-8")


def image_errors(image: dict, index: int) -> list:
    where = f"images[{index}]"
    errors = []
    # Every schema key must be present (notes may be EMPTY — catalog.py add
    # defaults it to "" — but the key itself is part of the documented schema).
    for key in IMAGE_KEYS:
        if key not in image:
            errors.append(f"{where}: missing '{key}'")
    for key in ("id", "url", "sha256", "filename", "distro", "desktop"):
        if not str(image.get(key, "")).strip():
            errors.append(f"{where}: missing '{key}'")
    url = str(image.get("url", ""))
    if url and not url.startswith("https://"):
        errors.append(f"{where}: url must be https, got {url}")
    if url and not url.startswith(RELEASE_URL_PREFIX):
        errors.append(
            f"{where}: url must be hosted under {RELEASE_URL_PREFIX} (public repo releases), got {url}"
        )
    sha = str(image.get("sha256", ""))
    if sha and not SHA256_RE.match(sha):
        errors.append(f"{where}: sha256 must be 64 hex chars, got {sha!r}")
    size = image.get("size_bytes", 0)
    if not isinstance(size, int) or isinstance(size, bool) or size <= 0:
        errors.append(f"{where}: size_bytes must be a positive integer, got {size!r}")
    version = str(image.get("version", ""))
    if not re.match(r"^\d+\.\d+\.\d+$", version):
        errors.append(f"{where}: version must look like 1.0.0, got {version!r}")
    tag = str(image.get("tag", ""))
    # Unconditional: an EMPTY tag must fail too (it would 404 at download
    # time) — the old `if tag and ...` guard silently blessed a missing tag.
    if tag != f"v{version}":
        errors.append(f"{where}: tag '{tag}' should be 'v{version}'")
    distro = str(image.get("distro", "")).strip().lower()
    if distro and distro not in ALLOWED_DISTROS:
        errors.append(f"{where}: unknown distro {distro!r} (allowed: {sorted(ALLOWED_DISTROS)})")
    desktop = str(image.get("desktop", "")).strip().lower()
    if desktop and desktop not in ALLOWED_DESKTOPS:
        errors.append(f"{where}: unknown desktop {desktop!r} (allowed: {sorted(ALLOWED_DESKTOPS)})")
    arch = str(image.get("arch", "aarch64"))
    if arch != "aarch64":
        errors.append(f"{where}: only arch 'aarch64' is published, got {arch!r}")
    for key in image:
        if key not in IMAGE_KEYS:
            errors.append(f"{where}: unexpected key '{key}' (public catalog has no encrypted fields)")
        if ".plbk" in str(image[key]):
            errors.append(f"{where}: '{key}' must not reference .plbk files")
    return errors


def add_manifest_arg(parser: argparse.ArgumentParser) -> None:
    """--manifest is the repo-root manifest.json by default; a bare positional
    (e.g. `catalog.py validate manifest.json`) is accepted too."""
    parser.add_argument("manifest_pos", nargs="?", default=None, help="path to manifest.json (default: ./manifest.json)")
    parser.add_argument("--manifest", default=None, help="path to manifest.json (default: ./manifest.json)")


def manifest_path(args: argparse.Namespace) -> str:
    return args.manifest or args.manifest_pos or "manifest.json"


def cmd_add(args: argparse.Namespace) -> int:
    args.manifest = manifest_path(args)
    data = load_manifest(args.manifest)
    images = data.setdefault("images", [])
    entry = {
        "id": args.id,
        "version": args.version,
        "tag": args.tag or f"v{args.version}",
        "filename": args.filename,
        "url": args.url,
        "sha256": args.sha256,
        "size_bytes": args.size,
        "arch": args.arch,
        "distro": args.distro,
        "desktop": args.desktop,
        "notes": args.notes or "",
    }
    # Upsert by id: one catalog entry per distro+desktop combo (latest version).
    for i, existing in enumerate(images):
        if existing.get("id") == entry["id"]:
            old = images[i]
            if old.get("version") == entry["version"] and old.get("sha256") != entry["sha256"]:
                raise SystemExit(
                    f"{args.manifest}: {entry['id']} {entry['version']} already exists with a "
                    "different sha256 — published assets are immutable; bump the version"
                )
            images[i] = entry
            break
    else:
        images.append(entry)
    # Keep a stable distro order: debian, ubuntu, fedora, kali, alpine, archlinux, then the rest.
    # NOTE: unlisted distros must sort AFTER every named entry (default len(order),
    # not a hardcoded number that collides with a named rank and interleaves
    # "the rest" with e.g. alma/parrot/gentoo).
    order = {
        "debian": 0, "ubuntu": 1, "fedora": 2, "kali": 3, "alpine": 4, "archlinux": 5,
        "manjaro": 6, "opensuse-tumbleweed": 7, "rocky": 8, "alma": 9,
        "parrot": 10, "gentoo": 11,
    }
    images.sort(key=lambda m: (order.get(str(m.get("distro", "")).lower(), len(order)),
                               str(m.get("desktop", "")), str(m.get("version", ""))))
    data["updated_at"] = now_iso()
    data.setdefault("latest", "")
    save_manifest(args.manifest, data)
    print(f"manifest: upserted {entry['id']} v{entry['version']} ({entry['filename']})")
    return 0


def cmd_validate(args: argparse.Namespace) -> int:
    args.manifest = manifest_path(args)
    data = load_manifest(args.manifest)
    errors = []
    if data.get("schema") != 1:
        errors.append(f"schema must be 1, got {data.get('schema')!r}")
    url = data.get("manifest_url", "")
    if url != DEFAULT_MANIFEST_URL:
        errors.append(f"manifest_url must be {DEFAULT_MANIFEST_URL}, got {url!r}")
    if data.get("repo", "") != DEFAULT_REPO:
        errors.append(f"repo must be {DEFAULT_REPO!r}, got {data.get('repo')!r}")
    if ".plbk" in json.dumps(data):
        errors.append("manifest must not contain any .plbk reference (public pipeline)")
    for key in ("hidden_distros", "hidden_combos"):
        if not isinstance(data.get(key, []), list):
            errors.append(f"{key} must be a list")
    images = data.get("images", [])
    if not isinstance(images, list):
        errors.append("images must be a list")
        images = []
    seen = {}
    for i, image in enumerate(images):
        if not isinstance(image, dict):
            errors.append(f"images[{i}] must be an object")
            continue
        errors.extend(image_errors(image, i))
        key = (str(image.get("distro", "")).lower(), str(image.get("desktop", "")).lower())
        if key in seen:
            errors.append(
                f"images[{i}]: duplicate distro/desktop combo {key[0]}/{key[1]} "
                f"(also images[{seen[key]}]) — one entry per combo (upsert by id)"
            )
        else:
            seen[key] = i
    if errors:
        for e in errors:
            print(f"ERROR {args.manifest}: {e}", file=sys.stderr)
        return 1
    print(f"OK {args.manifest}: schema=1, images={len(images)}, repo={DEFAULT_REPO} (public, unencrypted)")
    return 0


def cmd_next_version(args: argparse.Namespace) -> int:
    args.manifest = manifest_path(args)
    data = load_manifest(args.manifest)
    versions = [
        str(m.get("version", ""))
        for m in data.get("images", [])
        if str(m.get("distro", "")).lower() == args.distro
        and str(m.get("desktop", "")).lower() == args.desktop
    ]
    if not versions:
        print("1.0.0")
        return 0
    best = max(
        (tuple(int(p) for p in v.split(".")) if re.match(r"^\d+\.\d+\.\d+$", v) else (0, 0, 0)
         for v in versions),
        default=(1, 0, 0),
    )
    print(f"{best[0]}.{best[1]}.{best[2] + 1}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Public catalog helper for the OpenVM image pipeline")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_add = sub.add_parser("add", help="upsert an image entry (by id) into manifest.json")
    add_manifest_arg(p_add)
    p_add.add_argument("--id", required=True, help="catalog id, e.g. debian-xfce")
    p_add.add_argument("--version", required=True, help="image version, e.g. 1.0.0")
    p_add.add_argument("--tag", default="", help="release tag (default: v<version>)")
    p_add.add_argument("--filename", required=True)
    p_add.add_argument("--url", required=True)
    p_add.add_argument("--sha256", required=True)
    p_add.add_argument("--size", type=int, required=True, help="size_bytes")
    p_add.add_argument("--distro", required=True)
    p_add.add_argument("--desktop", required=True)
    p_add.add_argument("--arch", default="aarch64")
    p_add.add_argument("--notes", default="")
    p_add.set_defaults(func=cmd_add)

    p_val = sub.add_parser("validate", help="validate manifest.json against the public schema")
    add_manifest_arg(p_val)
    p_val.set_defaults(func=cmd_validate)

    p_ver = sub.add_parser("next-version", help="print the next patch version for a distro+desktop combo")
    add_manifest_arg(p_ver)
    p_ver.add_argument("--distro", required=True)
    p_ver.add_argument("--desktop", required=True)
    p_ver.set_defaults(func=cmd_next_version)

    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
