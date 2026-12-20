#!/usr/bin/env python3
"""t01_no_snackbar — no Snackbar/Toast usage under app/src/main (Kotlin+XML).

Violation: an app/src/main file with a .kt/.java/.xml extension containing
the case-sensitive identifier fragment `Snackbar` or `Toast` (the
android.widget.Toast and Compose Snackbar/SnackbarHost APIs).

Allowlisted exceptions come from rattle/allowlist.txt
(`<repo-relative-path>:<pattern>` lines, pattern = Snackbar or Toast).
"""

import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

PATTERNS = ("Snackbar", "Toast")
SCAN_ROOT = "app/src/main"
SUFFIXES = (".kt", ".java", ".xml")


def main():
    violations = []
    scanned = 0
    for rel in _common.iter_files(SCAN_ROOT, suffixes=SUFFIXES):
        scanned += 1
        text = _common.read_text(rel)
        for pattern in PATTERNS:
            if pattern in text:
                violations.append((rel, pattern))

    entries, malformed = _common.load_allowlist()
    unaccepted = _common.report(violations, entries, malformed)

    print(f"t01_no_snackbar: scanned {scanned} Kotlin/Java/XML files under {SCAN_ROOT}")
    if unaccepted:
        print(f"t01_no_snackbar: FAIL — {len(unaccepted)} unaccepted Snackbar/Toast usage(s)")
        return 1
    print("t01_no_snackbar: PASS — every Snackbar/Toast hit is an allowlisted exception")
    return 0


if __name__ == "__main__":
    sys.exit(main())
