# t08_workflows_yaml — every GitHub workflow must be valid YAML

## What it verifies

Every `.github/workflows/*.yml` (and `.yaml`) file:

* **Normal path** — parses with PyYAML (preinstalled on `ubuntu-latest`
  runners and in the dev sandbox); the parsed document must be a mapping
  with a non-empty `jobs` mapping and a trigger key. Note: YAML 1.1 parses
  the `on:` key as boolean `True` — both spellings are accepted.
* **Fallback path** — if PyYAML is unavailable in the runtime, degrade to
  a structural text check (non-empty file, contains `on:` or `true:` and a
  `jobs:` key). The task **never** fails solely because PyYAML is missing.

## Pass criteria

All workflow files pass the applicable check. No allowlist entries.

This is the harness's own cross-check demanded by the mandate: every
workflow this repo ships (including future ones) must at minimum be
machine-parseable before GitHub ever sees it.
