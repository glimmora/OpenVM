#!/usr/bin/env python3
"""t06_no_placeholders — no TODO/FIXME/XXX/staged-but-incomplete markers in app/src/main.

Scans every text file under app/src/main (all file types; binaries are
skipped) for:

  * \\bTODO\\b, \\bFIXME\\b, \\bXXX\\b (case-sensitive, word-bounded — the
    mktemp template `passwd.XXXXXX` is NOT a placeholder marker and must
    not be flagged, hence the word boundary);
  * the phrase `staged-but-incomplete` / `staged but incomplete`
    (case-insensitive).

Accepted exceptions come from rattle/allowlist.txt
(`<repo-relative-path>:<pattern>` lines, pattern = TODO | FIXME | XXX |
staged-but-incomplete). Current exceptions are vendored third-party code
under app/src/main/cpp (upstream X.Org sources that we do not edit).
"""

import os
import re
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

SCAN_ROOT = "app/src/main"
WORD_MARKERS = re.compile(r"\b(TODO|FIXME|XXX)\b")  # case-sensitive by convention
PHRASE_MARKER = re.compile(r"staged[- ]but[- ]incomplete", re.IGNORECASE)
PHRASE_TOKEN = "staged-but-incomplete"


def main():
    violations = set()
    scanned = 0
    for rel in _common.iter_files(SCAN_ROOT):
        if _common.is_binary(os.path.join(_common.ROOT, rel)):
            continue
        scanned += 1
        text = _common.read_text(rel)
        for match in WORD_MARKERS.finditer(text):
            violations.add((rel, match.group(1)))
        if PHRASE_MARKER.search(text):
            violations.add((rel, PHRASE_TOKEN))

    entries, malformed = _common.load_allowlist()
    unaccepted = _common.report(sorted(violations), entries, malformed)

    print(f"t06_no_placeholders: scanned {scanned} text files under {SCAN_ROOT}")
    if unaccepted:
        print(f"t06_no_placeholders: FAIL — {len(unaccepted)} unaccepted placeholder marker(s)")
        return 1
    print("t06_no_placeholders: PASS — no new TODO/FIXME/XXX markers outside the allowlist")
    return 0


if __name__ == "__main__":
    sys.exit(main())
