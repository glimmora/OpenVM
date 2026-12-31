#!/usr/bin/env python3
"""Select OpenVM rootfs images for the Distro test matrix CI workflow.

Reads manifest.json, applies the requested scope plus the optional image-id
filter and emits the GitHub Actions matrix (JSON: {"id": [...]}) to
$GITHUB_OUTPUT (when --github-output is passed).

Scopes:
  smoke  — every image id in the catalog (cheap: download + sha256 + tar only)
  boot   — the fixed representative 14 (chroot boot + user/probe + package mgr)
  full   — every image id, at boot depth

The optional --images "a,b,c" filter intersects the scope selection. Unknown
ids are a hard error (a typo must never silently skip testing), and an empty
intersection is a hard error too.

Exit codes: 0 = ok, 1 = selection error (job fails fast in the prepare step).
"""

import argparse
import json
import sys

# Representative boot set (scope=boot): the distro families the app supports
# first-class plus one real NixOS container tarball. Deliberately small —
# boot-depth jobs run the guest under qemu-user-static and take 15-35 min
# each, and none of these images exceeds ~900 MB compressed.
BOOT_REPRESENTATIVE = [
    "debian-minimal",
    "debian-xfce",
    "ubuntu-minimal",
    "ubuntu-xfce",
    "alpine-minimal",
    "archlinux-minimal",
    "archlinux-xfce",
    "fedora-minimal",
    "opensuse-minimal",
    "void-minimal",
    "kali-minimal",
    "manjaro-minimal",
    "rocky-minimal",
    "nixos-full-minimal",
]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", default="manifest.json",
                        help="path to the image catalog (default: manifest.json)")
    parser.add_argument("--scope", required=True, choices=["smoke", "boot", "full"],
                        help="test depth for the matrix selection")
    parser.add_argument("--images", default="",
                        help="optional comma-separated image-id filter applied to the scope selection")
    parser.add_argument("--github-output", default="",
                        help="path of $GITHUB_OUTPUT to append matrix/scope/count lines to")
    args = parser.parse_args()

    with open(args.manifest, encoding="utf-8") as handle:
        manifest = json.load(handle)

    catalog = [image["id"] for image in manifest.get("images", [])]
    if not catalog:
        print(f"::error::{args.manifest} contains no images", file=sys.stderr)
        return 1

    if args.scope == "boot":
        missing = [i for i in BOOT_REPRESENTATIVE if i not in catalog]
        if missing:
            print(f"::error::boot representative ids missing from {args.manifest}: {missing}",
                  file=sys.stderr)
            return 1
        selected = list(BOOT_REPRESENTATIVE)
    else:  # smoke | full → the whole catalog
        selected = list(catalog)

    if args.images.strip():
        wanted = [s.strip() for s in args.images.split(",") if s.strip()]
        unknown = [w for w in wanted if w not in catalog]
        if unknown:
            print(f"::error::unknown image id(s) in --images filter: {unknown} "
                  f"(catalog has {len(catalog)} ids)", file=sys.stderr)
            return 1
        selected = [i for i in selected if i in wanted]
        if not selected:
            print(f"::error::image filter {wanted} selects nothing for scope={args.scope}",
                  file=sys.stderr)
            return 1

    matrix = json.dumps({"id": selected}, separators=(",", ":"))
    count = len(selected)
    print(f"scope={args.scope}: selected {count} image(s)")
    print(", ".join(selected))

    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as out:
            out.write(f"matrix={matrix}\n")
            out.write(f"scope={args.scope}\n")
            out.write(f"count={count}\n")

    return 0


if __name__ == "__main__":
    sys.exit(main())
