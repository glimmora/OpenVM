#!/usr/bin/env python3
"""OpenVM manifest verifier — prove every installable OS image is intact and downloadable.

Modes
  --offline  Structural checks only (Step 1). ZERO network access — safe for CI.
  --online   Structural + network checks (default when the network is up):
               Step 2  liveness — HEAD every image URL, follow the redirect
                       chain manually (github.com 302 -> release-assets.
                       githubusercontent.com 200), assert final HTTP 200 and
                       the LAST Content-Length header seen across all hops ==
                       size_bytes (intermediate hops advertise 0 — parse
                       carefully, exactly like `curl -sIL`);
               Step 3  release cross-check — GET api.github.com /releases with
                       Link-header pagination (<= --max-api-pages pages,
                       total api.github.com calls kept well under the 60/h
                       unauthenticated limit), assert every manifest asset
                       exists in its tag's release with the exact size, and
                       list orphan *.tar.gz assets plus tags carrying both
                       APK and tar.gz assets;
               Step 4  sha256 spot proof — download the N smallest images
                       (--spot-check, default 2) fully and compare digests.
  (default)  auto: --online when the network is reachable; otherwise degrade
             to structural-only with a clear note (never silently skip).

Output: one line per image for the structural pass (OK or the failed
invariants), one line per image for liveness, a cross-check summary and a
final verdict. Failures are always prefixed FAIL.

Exit codes
  0   every check that ran passed
  1   at least one check FAILED (catalog bug — see the FAIL lines)
  2   verification INCOMPLETE (network unreachable or api.github.com rate
      limit hit before the online checks finished) but nothing failed

stdlib only. Public unauthenticated access only — no tokens, no auth headers.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

UA = "openvm-manifest-verifier/1.0 (+https://github.com/glimmora/OpenVM distro-matrix)"
GITHUB_HOST = "https://github.com"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
SLUG_RE = re.compile(r"^[a-z0-9]+(?:-[a-z0-9]+)*$")
VERSION_RE = re.compile(r"^\d+\.\d+\.\d+$")
REDIRECT_CODES = {301, 302, 303, 307, 308}
# Same 11 keys as tools/catalog.py IMAGE_KEYS — every one must be present.
REQUIRED_KEYS = (
    "id", "version", "tag", "filename", "url", "sha256",
    "size_bytes", "arch", "distro", "desktop", "notes",
)


class RateLimited(Exception):
    """api.github.com returned 403/429 with the rate limit exhausted."""

    def __init__(self, message: str, reset_epoch: int = 0):
        super().__init__(message)
        self.reset_epoch = reset_epoch


class NetworkError(Exception):
    """Host unreachable / DNS failure — not a verdict about the catalog."""


# ---------------------------------------------------------------------------
# Step 1 — structural (offline) checks
# ---------------------------------------------------------------------------

def structural_report(manifest: dict) -> tuple[list[str], list[str]]:
    """Return (per-image lines, failed-image-lines) for the manifest invariants."""
    lines: list[str] = []
    failed: list[str] = []
    root_errors: list[str] = []

    if manifest.get("schema") != 1:
        root_errors.append(f"schema must be 1, got {manifest.get('schema')!r}")
    images = manifest.get("images")
    if not isinstance(images, list):
        root_errors.append(f"images must be a list, got {type(images).__name__}")
        images = []

    seen_ids: dict[str, int] = {}
    seen_sha: dict[str, int] = {}
    for index, image in enumerate(images):
        iid = str(image.get("id", "<missing>"))
        errs: list[str] = []

        if not isinstance(image, dict):
            errs.append(f"entry is {type(image).__name__}, not an object")
            iid = f"images[{index}]"
        else:
            for key in REQUIRED_KEYS:
                if key not in image:
                    errs.append(f"missing required key {key!r}")
            if not SLUG_RE.match(iid):
                errs.append(f"id {iid!r} is not a lowercase slug")
            elif iid in seen_ids:
                errs.append(f"duplicate id (also images[{seen_ids[iid]}])")
            else:
                seen_ids[iid] = index

            version = str(image.get("version", ""))
            if not VERSION_RE.match(version):
                errs.append(f"version {version!r} does not match X.Y.Z")
            tag = str(image.get("tag", ""))
            if tag != f"v{version}":
                errs.append(f"tag {tag!r} != 'v' + version ('v{version}')")

            expected_fn = f"openvm-{iid}-aarch64-{version}.tar.gz"
            if image.get("filename") != expected_fn:
                errs.append(f"filename {image.get('filename')!r} != {expected_fn!r}")

            expected_url = (
                f"https://github.com/glimmora/OpenVM/releases/download/"
                f"{tag}/{image.get('filename', '')}"
            )
            if image.get("url") != expected_url:
                errs.append(f"url {image.get('url')!r} != {expected_url!r}")

            sha = str(image.get("sha256", ""))
            if not SHA256_RE.match(sha):
                errs.append(f"sha256 {sha!r} does not match ^[0-9a-f]{{64}}$")
            elif sha in seen_sha:
                errs.append(f"duplicate sha256 (also images[{seen_sha[sha]}])")
            else:
                seen_sha[sha] = index

            size = image.get("size_bytes")
            if not isinstance(size, int) or isinstance(size, bool):
                errs.append(f"size_bytes {size!r} is not an integer")
            elif size <= 0:
                errs.append(f"size_bytes {size} is not > 0")

            if image.get("arch") != "aarch64":
                errs.append(f"arch {image.get('arch')!r} != 'aarch64'")
            # distro/desktop are functional fields and must be non-empty;
            # notes may legitimately be empty (tools/catalog.py --notes
            # defaults to "") — only its presence is required (checked above).
            for key in ("distro", "desktop"):
                if not str(image.get(key, "")).strip():
                    errs.append(f"{key} is empty")

        where = iid if isinstance(image, dict) and iid else f"images[{index}]"
        if errs:
            lines.append(f"FAIL {where}: " + "; ".join(errs))
            failed.append(where)
        else:
            lines.append(f"OK {where}")

    for err in root_errors:
        lines.append(f"FAIL manifest: {err}")
        failed.append("manifest")
    return lines, failed


# ---------------------------------------------------------------------------
# Step 2 — liveness: HEAD every URL, follow redirects by hand
# ---------------------------------------------------------------------------

class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """Return None so 3xx responses surface as HTTPError for manual following."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: D102
        return None


_OPENER = urllib.request.build_opener(_NoRedirect())


def head_chain(url: str, timeout: float, max_hops: int = 10):
    """HEAD `url`, following redirects manually.

    Returns (final_status, content_lengths_in_order, final_url).
    content_lengths collects EVERY Content-Length header of EVERY hop in
    arrival order — the LAST one is the real object size (github.com's 302
    advertises content-length: 0).
    """
    lengths: list[str] = []
    current = url
    for _ in range(max_hops):
        req = urllib.request.Request(current, method="HEAD", headers={"User-Agent": UA})
        try:
            with _OPENER.open(req, timeout=timeout) as resp:
                lengths.extend(resp.headers.get_all("Content-Length") or [])
                return resp.status, lengths, current
        except urllib.error.HTTPError as err:
            lengths.extend(err.headers.get_all("Content-Length") or [])
            if err.code in REDIRECT_CODES:
                location = err.headers.get("Location")
                if not location:
                    return err.code, lengths, current
                current = urllib.parse.urljoin(current, location)
                continue
            return err.code, lengths, current
        except (urllib.error.URLError, TimeoutError, OSError) as err:
            raise NetworkError(f"{type(err).__name__}: {err}") from err
    return 0, lengths, current


def liveness_check(images: list, timeout: float, sleep_s: float):
    """HEAD-check every image URL. Returns (lines, failures, network_ok)."""
    lines: list[str] = []
    failures: list[str] = []
    network_errors = 0
    for index, image in enumerate(images, start=1):
        iid = image["id"]
        try:
            status, lengths, final_url = head_chain(image["url"], timeout)
        except NetworkError as err:
            network_errors += 1
            lines.append(f"FAIL {iid}: network error during HEAD: {err}")
            failures.append(iid)
            time.sleep(sleep_s)
            continue
        if status != 200:
            lines.append(f"FAIL {iid}: final HTTP {status} (expected 200) via {final_url}")
            failures.append(iid)
        elif not lengths:
            lines.append(f"FAIL {iid}: HTTP 200 but no Content-Length in the redirect chain")
            failures.append(iid)
        else:
            try:
                actual = int(lengths[-1])  # LAST Content-Length across all hops
            except ValueError:
                lines.append(
                    f"FAIL {iid}: malformed Content-Length {lengths[-1]!r} "
                    "in the redirect chain"
                )
                failures.append(iid)
                time.sleep(sleep_s)
                continue
            expected = image["size_bytes"]
            if actual != expected:
                lines.append(
                    f"FAIL {iid}: Content-Length mismatch — manifest size_bytes={expected} "
                    f"but asset serves {actual} ({len(lengths)} Content-Length headers in chain)"
                )
                failures.append(iid)
            else:
                lines.append(f"LIVE-OK {iid}: HTTP 200, content-length={actual} == size_bytes")
        time.sleep(sleep_s)
    return lines, failures, network_errors


# ---------------------------------------------------------------------------
# Step 3 — release cross-check via api.github.com (Link-header pagination)
# ---------------------------------------------------------------------------

def _next_link(link_header: str | None) -> str | None:
    if not link_header:
        return None
    for part in link_header.split(","):
        match = re.search(r'<([^>]+)>\s*;\s*rel="?next"?', part)
        if match:
            return match.group(1)
    return None


def api_get(url: str, timeout: float):
    """GET a api.github.com URL unauthenticated. Raises RateLimited on 403/429 limit."""
    req = urllib.request.Request(
        url, headers={"User-Agent": UA, "Accept": "application/vnd.github+json"}
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.headers, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as err:
        if err.code in (403, 429):
            remaining = (err.headers.get("X-RateLimit-Remaining") or "").strip()
            if remaining == "0":
                reset = int(err.headers.get("X-RateLimit-Reset") or 0)
                wait = max(0, reset - int(time.time()))
                raise RateLimited(
                    f"api.github.com rate limit exhausted (resets in ~{wait // 60} min)",
                    reset_epoch=reset,
                ) from err
        raise


def fetch_releases(repo: str, timeout: float, max_pages: int, sleep_s: float,
                   api_wait: float = 0.0):
    """Paginate /releases?per_page=100 via the Link header.

    Returns (releases, api_calls). releases: list of raw release dicts.
    On a rate limit, waits up to `api_wait` seconds for the reset when
    positive (bounded, so a CI job cannot hang forever), else propagates
    RateLimited to the caller for the graceful skip path.
    """
    releases: list[dict] = []
    url: str | None = f"https://api.github.com/repos/{repo}/releases?per_page=100"
    calls = 0
    attempts = 0
    while url and calls < max_pages and attempts < max_pages * 3:
        attempts += 1
        try:
            status, headers, page = api_get(url, timeout)
        except RateLimited as err:
            wait = max(0, err.reset_epoch - int(time.time())) + 2
            if api_wait > 0 and wait <= api_wait + 2:
                print(f"note: api.github.com rate-limited; sleeping {wait}s for the "
                      f"window to reset (--api-wait {api_wait:.0f}s)")
                time.sleep(wait)
                continue
            raise
        calls += 1
        if status != 200 or not isinstance(page, list):
            raise NetworkError(f"unexpected /releases response: HTTP {status}")
        releases.extend(page)
        url = _next_link(headers.get("Link"))
        if url:
            time.sleep(sleep_s)
    if url:  # pagination not exhausted within max_pages — say so, keep results
        print(f"note: stopped after {calls} api pages (--max-api-pages); "
              f"{len(releases)} releases fetched so far")
    return releases, calls


def cross_check(images: list, releases: list):
    """Compare the manifest against the release asset map.

    Returns (lines, failures).
    """
    lines: list[str] = []
    failures: list[str] = []
    tag_assets: dict[str, dict[str, dict]] = {}
    for release in releases:
        tag = release.get("tag_name", "")
        assets = {
            a.get("name", ""): a
            for a in release.get("assets", []) or []
            if a.get("state", "uploaded") != "starter"
        }
        tag_assets[tag] = assets

    referenced = {(img["tag"], img["filename"]) for img in images}

    for image in images:
        iid, tag, filename = image["id"], image["tag"], image["filename"]
        if tag not in tag_assets:
            lines.append(f"FAIL {iid}: release tag {tag!r} not found on GitHub")
            failures.append(iid)
            continue
        asset = tag_assets[tag].get(filename)
        if asset is None:
            lines.append(
                f"FAIL {iid}: asset {filename!r} missing from release {tag} "
                f"(assets: {sorted(tag_assets[tag]) or 'NONE'})"
            )
            failures.append(iid)
            continue
        actual = asset.get("size")
        if actual != image["size_bytes"]:
            lines.append(
                f"FAIL {iid}: release asset size {actual} != manifest size_bytes "
                f"{image['size_bytes']} (tag {tag})"
            )
            failures.append(iid)
        else:
            lines.append(
                f"ASSET-OK {iid}: release {tag} asset {filename} size={actual}"
            )

    orphans = []
    for tag, assets in sorted(tag_assets.items()):
        for name, asset in sorted(assets.items()):
            if name.endswith(".tar.gz") and (tag, name) not in referenced:
                orphans.append((tag, name, asset.get("size")))
    for tag, name, size in orphans:
        lines.append(f"ORPHAN-ASSET release {tag}: {name} ({size} bytes) — .tar.gz not referenced by manifest")

    mixed = []
    for tag, assets in sorted(tag_assets.items()):
        has_apk = any(n.endswith(".apk") for n in assets)
        has_tar = any(n.endswith(".tar.gz") for n in assets)
        if has_apk and has_tar:
            mixed.append((tag, sorted(assets)))
    for tag, names in mixed:
        lines.append(f"MIXED-RELEASE {tag}: carries BOTH apk and tar.gz assets: {names}")

    lines.append(
        f"cross-check summary: {len(tag_assets)} releases, "
        f"{len(images)} manifest images, {len(orphans)} orphan .tar.gz asset(s), "
        f"{len(mixed)} tag(s) with both APK and tar.gz assets"
    )
    return lines, failures


# ---------------------------------------------------------------------------
# Step 4 — sha256 spot proof (download the N smallest images)
# ---------------------------------------------------------------------------

def spot_select(images: list, count: int):
    """The `count` smallest STRUCTURALLY-USABLE images (never crashes on a
    broken entry: a missing/non-int size_bytes just excludes it — its
    structural FAIL is already reported by Step 1)."""
    candidates = [
        img for img in images
        if isinstance(img, dict)
        and isinstance(img.get("size_bytes"), int)
        and not isinstance(img.get("size_bytes"), bool)
        and img["size_bytes"] > 0
        and all(str(img.get(k, "")).strip() for k in ("id", "filename", "url", "sha256"))
    ]
    return sorted(candidates, key=lambda img: img["size_bytes"])[:count]


def spot_check(images: list, count: int, timeout: float):
    """Fully download the `count` smallest images and compare sha256.

    Returns (lines, failures).
    """
    lines: list[str] = []
    failures: list[str] = []
    smallest = spot_select(images, count)
    if not smallest:
        return lines, failures
    with tempfile.TemporaryDirectory(prefix="openvm-verify-") as tmp:
        for image in smallest:
            iid = image["id"]
            dest = f"{tmp}/{image['filename']}"
            digest = hashlib.sha256()
            total = 0
            try:
                req = urllib.request.Request(image["url"], headers={"User-Agent": UA})
                with urllib.request.urlopen(req, timeout=timeout) as resp, open(dest, "wb") as out:
                    while True:
                        chunk = resp.read(1 << 20)
                        if not chunk:
                            break
                        out.write(chunk)
                        digest.update(chunk)
                        total += len(chunk)
            except (urllib.error.URLError, TimeoutError, OSError) as err:
                lines.append(f"FAIL {iid}: download error during spot check: {err}")
                failures.append(iid)
                continue
            actual = digest.hexdigest()
            if total != image["size_bytes"]:
                lines.append(
                    f"FAIL {iid}: downloaded {total} bytes but manifest size_bytes="
                    f"{image['size_bytes']}"
                )
                failures.append(iid)
            if actual != image["sha256"]:
                lines.append(
                    f"FAIL {iid}: sha256 mismatch — manifest {image['sha256']} "
                    f"but downloaded file hashes to {actual} ({total} bytes)"
                )
                failures.append(iid)
            if iid not in failures:
                lines.append(
                    f"SHA-OK {iid}: downloaded {total} bytes, sha256 {actual} == manifest"
                )
    return lines, failures


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------

def network_reachable(timeout: float) -> bool:
    try:
        req = urllib.request.Request(GITHUB_HOST, method="HEAD", headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return 200 <= resp.status < 500
    except (urllib.error.URLError, TimeoutError, OSError):
        return False


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--manifest", default="manifest.json",
                        help="path to the image catalog (default: manifest.json)")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--offline", action="store_true",
                      help="structural checks only — no network at all (CI-safe)")
    mode.add_argument("--online", action="store_true",
                      help="force the network checks (liveness + release cross-check + spot proof)")
    parser.add_argument("--timeout", type=float, default=60.0,
                        help="per-request timeout in seconds (default: 60)")
    parser.add_argument("--liveness-sleep", type=float, default=0.7,
                        help="politeness pause between image HEAD requests (default: 0.7s)")
    parser.add_argument("--api-sleep", type=float, default=2.0,
                        help="pause between api.github.com pages (default: 2.0s)")
    parser.add_argument("--max-api-pages", type=int, default=6,
                        help="Link-header pagination cap for /releases (default: 6)")
    parser.add_argument("--api-wait", type=float, default=0.0,
                        help="when api.github.com is rate-limited, wait up to this "
                             "many seconds for the window to reset instead of "
                             "skipping the cross-check (default: 0 = never wait)")
    parser.add_argument("--spot-check", type=int, default=2,
                        help="download and sha256-verify the N smallest images "
                             "in online mode (default: 2; 0 disables)")
    parser.add_argument("--repo", default="glimmora/OpenVM",
                        help="GitHub repo hosting the releases (default: glimmora/OpenVM)")
    args = parser.parse_args()

    try:
        with open(args.manifest, encoding="utf-8") as handle:
            manifest = json.load(handle)
    except (OSError, json.JSONDecodeError) as err:
        print(f"FAIL cannot load {args.manifest}: {err}")
        return 1

    images = manifest.get("images") if isinstance(manifest, dict) else None
    if not isinstance(images, list):
        print("FAIL manifest: 'images' is missing or not a list")
        return 1
    print(f"manifest {args.manifest}: {len(images)} image(s), schema={manifest.get('schema')!r}")

    # --- Step 1: structural (always) ---------------------------------------
    struct_lines, struct_failed = structural_report(manifest)
    for line in struct_lines:
        print(line)
    print(f"STEP1 structural: {len(images) - len([f for f in struct_failed if f != 'manifest'])}"
          f"/{len(images)} images OK"
          + ("" if "manifest" not in struct_failed else " (+ manifest-level error)"))

    failures = set(struct_failed)
    incomplete = False

    if args.offline:
        print("offline mode: network checks skipped (--offline)")
        print("VERDICT: " + ("FAIL" if failures else "PASS (structural only)"))
        return 1 if failures else 0

    # --- network steps (auto = online when reachable) ----------------------
    online = args.online or network_reachable(min(args.timeout, 15.0))
    if not online:
        print("note: network unreachable — degrading to structural-only "
              "(run with --offline to silence this, --online to force)")
        print("VERDICT: " + ("FAIL" if failures else "INCOMPLETE (no network)"))
        return 1 if failures else 2

    # Step 2: liveness
    print(f"STEP2 liveness: HEAD-checking {len(images)} URLs "
          f"(timeout {args.timeout:.0f}s, sleep {args.liveness_sleep}s)")
    live_lines, live_failed, net_errs = liveness_check(images, args.timeout, args.liveness_sleep)
    for line in live_lines:
        print(line)
    print(f"STEP2 liveness: {len(images) - len(live_failed)}/{len(images)} URLs OK "
          f"({len(live_failed)} failed, {net_errs} network error(s))")
    failures.update(live_failed)

    # Step 3: release cross-check (graceful on rate limit)
    print("STEP3 release cross-check: fetching api.github.com releases")
    try:
        releases, api_calls = fetch_releases(args.repo, args.timeout,
                                             args.max_api_pages, args.api_sleep,
                                             api_wait=args.api_wait)
        print(f"STEP3 fetched {len(releases)} release(s) in {api_calls} api call(s)")
        cross_lines, cross_failed = cross_check(images, releases)
        for line in cross_lines:
            print(line)
        failures.update(cross_failed)
    except RateLimited as err:
        print(f"note: release cross-check skipped — {err}")
        incomplete = True
    except NetworkError as err:
        print(f"note: release cross-check skipped — network problem: {err}")
        incomplete = True
    except urllib.error.HTTPError as err:
        # e.g. a 403 secondary rate limit (X-RateLimit-Remaining != 0) or a 5xx
        # — an API-side problem, not a verdict about the catalog.
        print(f"note: release cross-check skipped — api.github.com HTTP {err.code}: {err.reason}")
        incomplete = True
    except (json.JSONDecodeError, urllib.error.URLError, OSError, ValueError) as err:
        print(f"note: release cross-check skipped — unusable API response: "
              f"{type(err).__name__}: {err}")
        incomplete = True

    # Step 4: sha256 spot proof
    if args.spot_check > 0:
        smallest = spot_select(images, args.spot_check)
        print(f"STEP4 sha256 spot proof: downloading the {len(smallest)} smallest image(s): "
              + ", ".join(f"{i['id']} ({i['size_bytes']} B)" for i in smallest))
        spot_lines, spot_failed = spot_check(images, args.spot_check, args.timeout)
        for line in spot_lines:
            print(line)
        failures.update(spot_failed)
    else:
        print("STEP4 sha256 spot proof: disabled (--spot-check 0)")

    verdict = "FAIL" if failures else ("INCOMPLETE" if incomplete else "PASS")
    print(f"VERDICT: {verdict}"
          + (f" — {len(failures)} failing item(s): {sorted(failures)}" if failures else ""))
    return 1 if failures else (2 if incomplete else 0)


if __name__ == "__main__":
    sys.exit(main())
