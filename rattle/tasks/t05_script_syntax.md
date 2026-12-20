# t05_script_syntax — every repo script must parse

## What it verifies

* `bash -n` (parse-only, no execution) on every `*.sh` under `scripts/` —
  the repo-owned script tree. Vendored upstream shell scripts under
  `*/src/main/cpp/` are third-party code and deliberately out of scope.
* `python3 -m py_compile` (via the stdlib `py_compile` module, compiled to
  a temp file so no `__pycache__` pollutes the tree) on **every** `.py`
  file in the repository, including vendored trees.

## Pass criteria

* all `scripts/**/*.sh` pass `bash -n`;
* all repo `*.py` compile under Python 3, except allowlisted vendored
  Python-2 tooling (`<path>:py_compile` lines in `rattle/allowlist.txt` —
  currently the upstream X.Org `fdi2iclass.py`, which is never executed by
  our build; a `bash_n` pattern exists for symmetry if ever needed).
