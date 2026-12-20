#!/usr/bin/env python3
"""t04_secrets_hygiene — repo-wide scan for leaked credential material.

Scans every text file in the repository (skipping .git, build/IDE artifacts
and binary files) for:

  pattern name      detection
  ----------------  ------------------------------------------------------
  ghp_token         ghp_ followed by 20+ alphanumerics (classic GitHub PAT)
  github_pat        github_pat_ followed by 20+ token chars (fine-grained PAT)
  aws_access_key    AKIA followed by 16 uppercase alphanumerics (AWS key id)
  rsa_private_key   full PEM armor line of an RSA private key
  private_key       full PEM armor line of a PKCS#8 private key
  password_literal  password/secret/token/... assigned a quoted literal of
                    6+ characters on a single line, in NON-TEST sources only

The token/key patterns are deliberately anchored to their full real-world
shape (long token suffix / complete PEM armor) so that documentation quoting
a bare prefix or marker name does not self-trigger. The armor markers are
assembled at runtime so this checker's own source cannot contain a
byte-identical copy of what it detects.

Legitimate exceptions (e.g. test fixtures with dummy crypto material) are
allowlisted in rattle/allowlist.txt as `<path>:<pattern-name>` lines.
"""

import os
import re
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

MAX_SCAN_BYTES = 5 * 1024 * 1024  # per file; real repo text files are far smaller


def _pem_armor(body):
    """The full PEM armor line for a private-key block ('' or 'RSA ')."""
    return "-" * 5 + "BEGIN " + body + "PRIVATE KEY" + "-" * 5


PATTERNS = [
    ("ghp_token", re.compile(r"ghp_[A-Za-z0-9]{20,}")),
    ("github_pat", re.compile(r"github_pat_[A-Za-z0-9_]{20,}")),
    ("aws_access_key", re.compile(r"AKIA[0-9A-Z]{16}")),
    ("rsa_private_key", re.compile(re.escape(_pem_armor("RSA ")))),
    ("private_key", re.compile(re.escape(_pem_armor("")))),
    ("password_literal", re.compile(
        r"(?i)\b(password|passwd|secret|token|pwd|api_?key)\b[ \t]*[:=][ \t]*"
        r"[\"'][^\"'\n]{6,}[\"']")),
]

# The password_literal rule intentionally ignores test sources: fixtures may
# legitimately carry dummy credentials (real leaks of the token/key shapes
# above are still caught everywhere, tests included).
TEST_PATH_MARKERS = ("/src/test/", "/src/androidTest/", "/test/", "/androidTest/")


def is_test_path(rel):
    return any(marker in "/" + rel for marker in TEST_PATH_MARKERS)


def main():
    violations = []
    scanned = 0
    for rel in _common.iter_files("."):
        if _common.is_binary(os.path.join(_common.ROOT, rel)):
            continue
        scanned += 1
        try:
            with open(os.path.join(_common.ROOT, rel), "rb") as handle:
                data = handle.read(MAX_SCAN_BYTES)
            text = data.decode("utf-8", errors="replace")
        except OSError:
            continue
        for name, pattern in PATTERNS:
            if name == "password_literal" and is_test_path(rel):
                continue
            if pattern.search(text):
                violations.append((rel, name))

    entries, malformed = _common.load_allowlist()
    unaccepted = _common.report(violations, entries, malformed,
                                kind="LEAK CANDIDATE")

    print(f"t04_secrets_hygiene: scanned {scanned} text files")
    if unaccepted:
        print(f"t04_secrets_hygiene: FAIL — {len(unaccepted)} unaccepted leak candidate(s)")
        return 1
    print("t04_secrets_hygiene: PASS — no leaked-secret patterns outside the allowlist")
    return 0


if __name__ == "__main__":
    sys.exit(main())
