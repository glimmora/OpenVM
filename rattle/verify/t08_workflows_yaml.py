#!/usr/bin/env python3
"""t08_workflows_yaml — every .github/workflows/*.yml must be valid YAML.

Normal path: full parse with PyYAML (preinstalled on ubuntu-latest runners)
and structural sanity on the parsed document:

  * top level is a mapping with a `jobs` mapping containing >= 1 job;
  * a trigger key is present (`on:` — which PyYAML parses as the boolean
    True key — or `true:`, plus workflow_dispatch/schedule/push/pull_request
    under it).

Fallback path (PyYAML unavailable in the runtime): degrade to a structural
text check — file non-empty, contains a `on:` or `true:` key and a `jobs:`
key. The task NEVER fails solely because PyYAML is missing.
"""

import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import _common  # noqa: E402

try:
    import yaml
    HAVE_YAML = True
except ImportError:  # pragma: no cover — depends on the runtime
    yaml = None
    HAVE_YAML = False

WORKFLOWS_DIR = ".github/workflows"
TRIGGER_KEYS = ("on", True)  # PyYAML (YAML 1.1) parses `on:` as boolean True


def structural_text_check(text, path):
    problems = []
    if not text.strip():
        problems.append("file is empty")
    if "on:" not in text and "true:" not in text:
        problems.append("no `on:` trigger key found")
    if "jobs:" not in text:
        problems.append("no `jobs:` key found")
    return problems


def parsed_check(doc, path):
    problems = []
    if not isinstance(doc, dict):
        return [f"top level is {type(doc).__name__}, expected mapping"]
    jobs = doc.get("jobs")
    if not isinstance(jobs, dict) or not jobs:
        problems.append("`jobs` must be a non-empty mapping")
    has_trigger = any(key in doc for key in TRIGGER_KEYS)
    if not has_trigger:
        problems.append("no trigger key (`on:` / `true:`) found")
    return problems


def main():
    workflow_files = [rel for rel in _common.iter_files(WORKFLOWS_DIR,
                                                        suffixes=(".yml", ".yaml"))]
    if not workflow_files:
        print(f"t08_workflows_yaml: FAIL — no workflows found under {WORKFLOWS_DIR}")
        return 1

    failures = 0
    for rel in workflow_files:
        text = _common.read_text(rel)
        if HAVE_YAML:
            try:
                doc = yaml.safe_load(text)
            except yaml.YAMLError as exc:
                reason = str(exc).strip().splitlines()
                print(f"  YAML PARSE ERROR: {rel} — {reason[-1] if reason else exc}")
                failures += 1
                continue
            problems = parsed_check(doc, rel)
            mode = "parsed"
        else:
            problems = structural_text_check(text, rel)
            mode = "structural text check (PyYAML unavailable)"
        if problems:
            for problem in problems:
                print(f"  violation [{rel}]: {problem}")
            failures += 1
        else:
            print(f"  ok: {rel} ({mode})")

    print(f"t08_workflows_yaml: {len(workflow_files)} workflow file(s), "
          f"{'PyYAML full parse' if HAVE_YAML else 'structural fallback (no PyYAML)'}")
    if failures:
        print(f"t08_workflows_yaml: FAIL — {failures} invalid workflow file(s)")
        return 1
    print("t08_workflows_yaml: PASS — all workflow files are valid YAML with jobs + trigger")
    return 0


if __name__ == "__main__":
    sys.exit(main())
