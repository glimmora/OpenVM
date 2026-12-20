#!/usr/bin/env python3
"""t05_script_syntax — syntax-check the repository's scripts.

  * bash -n on every shell script under scripts/ (the repo-owned script
    tree — vendored upstream shell scripts under */cpp/ are not ours to
    gate and are deliberately out of scope);
  * python3 -m py_compile (via the stdlib py_compile module, compiled to a
    temp file so no __pycache__ pollutes the tree) on every .py file in the
    repository.

The one accepted exception class: vendored Python-2 tooling that is part of
an upstream third-party tree (see rattle/allowlist.txt, pattern py_compile).
"""

import os
import py_compile
import subprocess
import sys
import tempfile
import warnings

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402


def check_shell_scripts():
    """bash -n on scripts/**/*.sh. Returns (checked, failures)."""
    checked, failures = 0, []
    for rel in _common.iter_files("scripts", suffixes=(".sh",)):
        checked += 1
        proc = subprocess.run(["bash", "-n", os.path.join(_common.ROOT, rel)],
                              capture_output=True, text=True, timeout=30)
        if proc.returncode != 0:
            detail = (proc.stderr or "").strip().splitlines()
            failures.append((rel, "bash_n", detail[0] if detail else "bash -n failed"))
    return checked, failures


def check_python_files():
    """py_compile on every repo .py file. Returns (checked, failures)."""
    checked, failures = 0, []
    with tempfile.TemporaryDirectory(prefix="rattle-pyc-") as tmpdir:
        for rel in _common.iter_files(".", suffixes=(".py",)):
            checked += 1
            cfile = os.path.join(tmpdir, rel.replace("/", "_") + ".pyc")
            try:
                # SyntaxWarnings (e.g. legacy escape sequences in vendored
                # scripts) are noise for a syntax GATE — only hard errors fail.
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore")
                    py_compile.compile(os.path.join(_common.ROOT, rel), cfile=cfile,
                                       doraise=True)
            except py_compile.PyCompileError as exc:
                first = str(exc).strip().splitlines()
                failures.append((rel, "py_compile", first[-1] if first else str(exc)))
            except OSError as exc:
                failures.append((rel, "py_compile", str(exc)))
    return checked, failures


def main():
    failures = []
    shell_checked, shell_failures = check_shell_scripts()
    failures.extend(shell_failures)
    py_checked, py_failures = check_python_files()
    failures.extend(py_failures)

    # Known vendored Python-2 tooling is allowlisted (pattern: py_compile).
    entries, malformed = _common.load_allowlist()
    unaccepted = []
    for rel, pattern, detail in sorted(failures):
        if (rel, pattern) in entries:
            print(f"  accepted exception: {rel}:{pattern} (allowlist) — {detail}")
        else:
            unaccepted.append((rel, pattern, detail))
            print(f"  SYNTAX ERROR: {rel} — {detail}")
    for line in malformed:
        print(f"  MALFORMED allowlist line (not applied): {line}")
        unaccepted.append(("rattle/allowlist.txt", line, ""))

    print(f"t05_script_syntax: bash -n on {shell_checked} script(s) under scripts/, "
          f"py_compile on {py_checked} repo .py file(s)")
    if unaccepted:
        print(f"t05_script_syntax: FAIL — {len(unaccepted)} unaccepted syntax error(s)")
        return 1
    print("t05_script_syntax: PASS — all repo scripts parse cleanly")
    return 0


if __name__ == "__main__":
    sys.exit(main())
