#!/usr/bin/env python3
"""t07_test_hygiene — structural hygiene of the unit/instrumented test suites.

  1. every app/src/test/**/*Test.kt declares exactly `package com.openvm`
     (the repo-wide convention; keeps test discovery and androidTest merge
     predictable);
  2. no duplicate test class names within the unit-test tree and within the
     androidTest tree (duplicate class basenames across source sets collide
     in reports and IDE test discovery);
  3. app/src/androidTest contains at least one instrumented test file
     (guards against the connected suite silently disappearing — the E2E
     workflow would boot an emulator and run nothing).
"""

import os
import re
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

UNIT_ROOT = "app/src/test"
INSTR_ROOT = "app/src/androidTest"
PACKAGE_RE = re.compile(r"^package\s+(\S+)\s*$", re.MULTILINE)
# iter_files lowercases filenames before matching suffixes — keep them lowercase.
KT_SUFFIX = (".kt",)


def package_declaration(text):
    match = PACKAGE_RE.search(text)
    return match.group(1) if match else None


def main():
    failures = []

    # 1. package convention for every unit *Test.kt file
    unit_tests = [rel for rel in _common.iter_files(UNIT_ROOT, suffixes=KT_SUFFIX)
                  if rel.endswith("Test.kt")]
    if not unit_tests:
        failures.append(f"no *Test.kt files found under {UNIT_ROOT} — suite vanished?")
    bad_package = []
    for rel in unit_tests:
        declared = package_declaration(_common.read_text(rel))
        if declared != "com.openvm":
            bad_package.append((rel, declared))
    for rel, declared in bad_package:
        failures.append(f"{rel}: package is {declared!r}, expected 'com.openvm'")
    print(f"  ok: {len(unit_tests) - len(bad_package)}/{len(unit_tests)} "
          f"unit *Test.kt files declare package com.openvm")

    # 2. duplicate class names
    for root, label in ((UNIT_ROOT, "unit"), (INSTR_ROOT, "androidTest")):
        names = {}
        for rel in _common.iter_files(root, suffixes=KT_SUFFIX):
            names.setdefault(os.path.basename(rel), []).append(rel)
        for basename, paths in sorted(names.items()):
            if len(paths) > 1:
                failures.append(f"duplicate {label} test class name {basename}: {paths}")

    # 3. at least one instrumented test
    instr = list(_common.iter_files(INSTR_ROOT, suffixes=KT_SUFFIX))
    if not instr:
        failures.append("app/src/androidTest contains no .kt instrumented test")
    else:
        print(f"  ok: androidTest suite has {len(instr)} file(s)")

    if failures:
        for failure in failures:
            print(f"  violation: {failure}")
        print(f"t07_test_hygiene: FAIL — {len(failures)} violation(s)")
        return 1
    print("t07_test_hygiene: PASS — test package convention, unique class names, "
          "non-empty androidTest suite")
    return 0


if __name__ == "__main__":
    sys.exit(main())
