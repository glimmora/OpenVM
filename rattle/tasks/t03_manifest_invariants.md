# t03_manifest_invariants — structural integrity of the rootfs image catalog

## What it verifies

`manifest.json` (the container-image catalog the app and the distro-matrix
CI consume) is structurally sound. Structural only — no downloads, no
network, no checksum verification of remote artifacts.

If the distro-matrix owner's verifier `scripts/distro-matrix/verify-manifest.py`
exists, it is executed with `--offline` and its verdict is authoritative
(robust both before and after that script lands). Otherwise these inline
checks run:

* valid JSON object with top-level `schema`, `repo`, `manifest_url`, `images`;
* `schema == 1`; `images` is a non-empty list;
* every image carries `id`, `version`, `tag`, `filename`, `url`, `sha256`,
  `size_bytes`, `arch`, `distro`, `desktop`;
* ids unique, non-empty, space-free;
* `sha256` is 64 lowercase hex chars; `size_bytes` a positive integer;
* `arch == aarch64`; `filename` ends in `.tar.gz` and embeds arch + version;
* `tag == "v" + version`; `url` is an https GitHub release-download URL for
  exactly that tag (the asset `ContainerImageCatalog` downloads).

## Pass criteria

Owner verifier (when present) exits 0, or all inline checks pass.
No allowlist entries.
