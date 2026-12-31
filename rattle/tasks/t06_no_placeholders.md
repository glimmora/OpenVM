# t06_no_placeholders — no TODO/FIXME/XXX markers in app/src/main

## What it verifies

No placeholder / staged-but-incomplete markers may appear in text files
under `app/src/main` (any file type; binaries skipped):

* word-bounded, case-sensitive `TODO`, `FIXME`, `XXX`
  (word-bounded so the mktemp template `passwd.XXXXXX` is not flagged);
* the phrase `staged-but-incomplete` / `staged but incomplete`
  (case-insensitive).

## Why

Placeholder markers are how "temporarily incomplete" code ships to users.
The gate makes introducing one a visible CI failure instead of a code
review hope.

## Pass criteria

Every hit is an allowlisted exception (`<path>:TODO|FIXME|XXX|
staged-but-incomplete` in `rattle/allowlist.txt`). Current exceptions are
vendored upstream X.Org sources under `app/src/main/cpp` (not our code to
edit). New markers in app-owned files fail the gate.
