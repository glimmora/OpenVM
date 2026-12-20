#!/usr/bin/env python3
"""rattle harness runner — the repo-native "test everything with rattle" gate.

Discovers every task under rattle/verify/ (files named t<NN>_<name>.py),
runs each verify script as a subprocess (repository root as CWD), prints a
PASS/FAIL line per task plus a summary, and exits non-zero when any task
fails. See rattle/README.md for the mandate background, the task catalog
and the allowlist format.

Usage:
    python3 rattle/run.py              # run every task
    python3 rattle/run.py --list       # list discovered tasks
    python3 rattle/run.py t01 t03      # run a subset (short or full ids)

Constraints honored by every verify script: Python 3 stdlib only,
deterministic, no network, no gradle, no emulator, < 10 s per task.
"""

import argparse
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
VERIFY_DIR = os.path.join(HERE, "verify")
TASKS_DIR = os.path.join(HERE, "tasks")
TASK_FILE_RE = re.compile(r"^(t\d{2}_[a-z0-9_]+)\.py$")
PER_TASK_TIMEOUT_S = 60  # hard ceiling; tasks are designed to run in < 10 s


def discover_tasks():
    """Return [(task_id, script_path, title)] sorted by task id."""
    tasks = []
    if not os.path.isdir(VERIFY_DIR):
        return tasks
    for name in sorted(os.listdir(VERIFY_DIR)):
        match = TASK_FILE_RE.match(name)
        if not match:
            continue
        task_id = match.group(1)
        title = task_id
        spec = os.path.join(TASKS_DIR, f"{task_id}.md")
        if os.path.isfile(spec):
            with open(spec, encoding="utf-8") as handle:
                for line in handle:
                    line = line.strip().lstrip("#").strip()
                    if line:
                        title = line
                        break
        # drop a redundant leading "<task_id> — " from the spec heading
        for sep in (" — ", ": ", " - "):
            if title.startswith(task_id + sep):
                title = title[len(task_id) + len(sep):].strip()
                break
        tasks.append((task_id, os.path.join(VERIFY_DIR, name), title))
    return tasks


def run_task(task_id, script):
    """Run one verify script. Returns (passed, elapsed_seconds, output)."""
    started = time.monotonic()
    try:
        proc = subprocess.run(
            [sys.executable, script],
            cwd=ROOT,
            capture_output=True,
            text=True,
            timeout=PER_TASK_TIMEOUT_S,
        )
        output = (proc.stdout or "") + (proc.stderr or "")
        passed = proc.returncode == 0
    except subprocess.TimeoutExpired as exc:
        output = (exc.stdout or b"").decode("utf-8", "replace") if isinstance(
            exc.stdout, bytes) else (exc.stdout or "")
        output += f"\n[runner] task exceeded the {PER_TASK_TIMEOUT_S}s ceiling"
        passed = False
    return passed, time.monotonic() - started, output


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="rattle/run.py",
        description="Run the rattle spec-and-verify task suite "
                    "(the repo-native 'test everything with rattle' harness).")
    parser.add_argument("tasks", nargs="*",
                        help="optional subset: task ids (t01, t01_no_snackbar, ...)")
    parser.add_argument("--list", action="store_true",
                        help="list discovered tasks and exit")
    args = parser.parse_args(argv)

    tasks = discover_tasks()
    if not tasks:
        print("rattle: no tasks discovered under rattle/verify/ — harness misconfigured")
        return 2

    if args.list:
        print(f"{'task id':<28} title")
        for task_id, _script, title in tasks:
            print(f"{task_id:<28} {title}")
        return 0

    by_id = {task_id: (script, title) for task_id, script, title in tasks}
    by_prefix = {}
    for task_id, (script, title) in by_id.items():
        by_prefix.setdefault(task_id.split("_")[0], task_id)

    selected = []
    unknown = []
    for wanted in args.tasks:
        if wanted in by_id:
            selected.append(wanted)
        elif wanted in by_prefix:
            selected.append(by_prefix[wanted])
        else:
            unknown.append(wanted)
    if unknown:
        print(f"rattle: unknown task id(s): {', '.join(unknown)}")
        print("rattle: use --list to see the available tasks")
        return 2
    if not selected:
        selected = [task_id for task_id, _script, _title in tasks]

    print(f"rattle: running {len(selected)} task(s) against {os.path.basename(ROOT) or 'repo'}")
    print("=" * 78)
    results = []
    for task_id, script, title in tasks:
        if task_id not in selected:
            continue
        passed, elapsed, output = run_task(task_id, script)
        status = "PASS" if passed else "FAIL"
        print(f"[{status}] {task_id} — {title} ({elapsed:.2f}s)")
        if output.strip():
            for line in output.strip().splitlines():
                print(f"    {line}")
        results.append((task_id, passed))

    print("=" * 78)
    passed_count = sum(1 for _tid, ok in results if ok)
    failed = [tid for tid, ok in results if not ok]
    print(f"rattle: {passed_count}/{len(results)} task(s) passed")
    if failed:
        print(f"rattle: FAILED task(s): {', '.join(failed)}")
        return 1
    print("rattle: all tasks green")
    return 0


if __name__ == "__main__":
    sys.exit(main())
