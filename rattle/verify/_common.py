"""Shared helpers for the rattle verify scripts (Python 3 stdlib only).

Every rattle verify script is a standalone, deterministic check:
  * stdlib only, no network, no gradle, no emulator;
  * exits 0 when the task passes, 1 when it fails;
  * prints human-readable detail lines so a red CI job is self-explanatory.

Scripts import this module because `python3 rattle/verify/<task>.py` puts
rattle/verify/ itself at sys.path[0]. The runner (rattle/run.py) invokes each
verify script exactly that way, with the repository root as CWD.
"""

import os

# Repository root (rattle/verify/_common.py -> rattle/verify -> rattle -> root).
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

# The single allowlist file shared by all tasks that support exceptions.
ALLOWLIST_PATH = os.path.join(ROOT, "rattle", "allowlist.txt")

# Directories that never contain reviewable source (gitignored build/IDE
# artifacts). Skipped by repo-wide scans.
SKIP_DIRS = {
    ".git",          # git internals
    ".gradle",       # gradle daemon/cache spillover
    ".kotlin",       # kotlin 2.x session data
    ".cxx",          # AGP native build intermediates
    ".idea",         # IntelliJ
    "build",         # gradle build outputs (module-local)
    ".native-build", # scripts/build-toybox.sh pinned-source workspace
}


def load_allowlist():
    """Parse rattle/allowlist.txt.

    Format: one ``<repo-relative-path>:<pattern>`` line per accepted
    exception. ``#`` starts a comment; blank lines are ignored.

    Returns (entries, malformed) where ``entries`` is a set of
    ``(path, pattern)`` tuples and ``malformed`` is a list of unparsable
    non-comment lines (the caller decides to fail on them — a broken
    allowlist must never silently stop granting exceptions).
    """
    entries = set()
    malformed = []
    if not os.path.isfile(ALLOWLIST_PATH):
        return entries, malformed
    with open(ALLOWLIST_PATH, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if ":" not in line:
                malformed.append(line)
                continue
            path, pattern = line.split(":", 1)
            path = path.strip()
            pattern = pattern.strip()
            if not path or not pattern:
                malformed.append(line)
                continue
            entries.add((path, pattern))
    return entries, malformed


def allowlist_path(root, rel_path):
    """Repo-relative path of a file (normalized, forward slashes)."""
    return os.path.relpath(os.path.join(root, rel_path), root).replace(os.sep, "/")


def is_binary(path, chunk=8192):
    """True when the file looks binary (NUL byte in the first chunk)."""
    try:
        with open(path, "rb") as handle:
            return b"\x00" in handle.read(chunk)
    except OSError:
        return True


def iter_files(root, suffixes=None):
    """Yield repo-relative paths of files under ``root`` (skips SKIP_DIRS).

    ``suffixes``: optional tuple of lower-case file extensions (with dot,
    e.g. (".kt", ".xml")); None means "all files". Binary filtering is left
    to callers (is_binary()) because which files count as text is
    task-specific.
    """
    root_abs = os.path.join(ROOT, root) if not os.path.isabs(root) else root
    for dirpath, dirnames, filenames in os.walk(root_abs):
        dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIRS)
        for name in sorted(filenames):
            if suffixes is not None and not name.lower().endswith(suffixes):
                continue
            rel = os.path.relpath(os.path.join(dirpath, name), ROOT)
            yield rel.replace(os.sep, "/")


def read_text(rel_path):
    """Read a repo file as best-effort UTF-8 text."""
    with open(os.path.join(ROOT, rel_path), encoding="utf-8", errors="replace") as handle:
        return handle.read()


def report(violations, allowlist_entries, malformed, kind="violation"):
    """Print a violation report and return the list of UNaccepted violations.

    A violation is ``(rel_path, pattern)``. Violations matched by an
    allowlist entry are printed as accepted exceptions (the allowlist is
    intentionally a superset: sibling agents only remove code, so entries
    may go stale — that is reported as info, never as a failure).
    """
    unaccepted = []
    for rel_path, pattern in sorted(violations):
        if (rel_path, pattern) in allowlist_entries:
            print(f"  accepted exception: {rel_path}:{pattern} (allowlist)")
        else:
            unaccepted.append((rel_path, pattern))
            print(f"  {kind}: {rel_path}:{pattern}")
    if malformed:
        for line in malformed:
            print(f"  MALFORMED allowlist line (not applied): {line}")
        unaccepted.extend(("rattle/allowlist.txt", line) for line in malformed)
    return unaccepted
