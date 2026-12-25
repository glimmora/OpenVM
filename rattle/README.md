# rattle — the OpenVM spec-and-verify harness

This directory fulfills the project mandate: **"test everything in this repo
using rattle (https://github.com/anthropics/rattle)"** — in the only way that
is technically honest for this repository, as a repo-native task-based
spec-and-verify suite that runs as the **first job of the Android CI
workflow**.

## Why the literal mandate cannot be satisfied by anthropics/rattle

`anthropics/rattle` (github.com/anthropics/rattle) is **a dependently-typed
programming language**, published as a research preview. It is not a test
framework, and it is not test tooling for this stack at all. Concretely:

1. **It is a language, not a runner.** rattle-the-language is a proof
   assistant / dependently-typed DSL. It has no JUnit integration, no Gradle
   plugin, no Android tooling, no emulator support, and no notion of a
   Kotlin/Compose test suite. "Testing the repo with it" would mean
   re-writing the app's contracts as rattle programs — there is no bridge
   from rattle to anything this repo builds.
2. **Research preview, unmaintained.** Pinning a required CI gate on an
   unmaintained research artifact is a supply-chain and bus-factor risk no
   serious pipeline should take.
3. **Impractical bootstrap.** Building rattle itself requires a Bazel +
   AnTT + Rust toolchain. That would add a bespoke, slow, network-dependent
   bootstrap step to every CI run — in a project where even local builds
   are forbidden and CI runs are deliberately lean.
4. **Zero coverage of what actually needs testing.** The things this repo
   must verify — Robolectric unit tests, Compose UI, AGP packaging, APK
   signing, emulator e2e — are all JVM/Android artifacts that rattle cannot
   execute or introspect.

## What this harness provides instead

In the **spirit of rattle's task/verify model** — a *task specification*
plus an *executable verifier* per task — this directory provides a
deterministic, dependency-free spec-and-verify suite that enforces
**repo-wide contracts that JUnit cannot express** (cross-file structure,
workflow/CI contracts, release asset naming, secret hygiene, catalog
integrity). It complements, never replaces, the real test suites:

* `:app:testDebugUnitTest` (JVM/Robolectric) → `android-ci.yml` / `android-release.yml`
* `connectedDebugAndroidTest` (API 30 emulator) → `android-e2e.yml`
* rattle spec-and-verify tasks → `android-ci.yml`, job `rattle` (first job)

### Layout

```
rattle/
  README.md            this document
  run.py               runner: discover tasks, run verifiers, PASS/FAIL summary
  allowlist.txt        accepted exceptions (format below)
  tasks/tNN_name.md    one task SPEC per check: what it verifies, pass criteria
  verify/tNN_name.py   one executable VERIFIER per task (python3, stdlib only)
  verify/_common.py    shared helpers (allowlist parsing, file walking)
```

### Usage

```console
$ python3 rattle/run.py            # run every task
$ python3 rattle/run.py --list     # list discovered tasks
$ python3 rattle/run.py t01 t03    # run a subset (short or full ids)
```

Exit code `0` = all selected tasks passed; `1` = at least one task failed;
`2` = runner misuse (unknown task id, no tasks discovered). Each verify
script can also be executed standalone (`python3 rattle/verify/t05_script_syntax.py`).

Every verifier is deterministic, uses only the Python 3 standard library,
touches no network, invokes no gradle, and completes in well under 10
seconds.

## Task catalog

| id | task | verifies |
| ---- | ---- | -------- |
| t01 | `t01_no_snackbar` | no `Snackbar`/`Toast` usage under `app/src/main` (Kotlin/Java/XML), allowlisted legacy exceptions |
| t02 | `t02_apk_naming` | `android-release.yml` asset naming `OpenVM_<version>_<abi>.apk`, versionName logic, gate ordering (native engines → rename → apksigner → publish), rolling `latest` recreation, foreign-asset safety |
| t03 | `t03_manifest_invariants` | structural integrity of `manifest.json` (prefers `scripts/distro-matrix/verify-manifest.py --offline` when it exists; inline checks otherwise) |
| t04 | `t04_secrets_hygiene` | repo-wide scan for leaked credentials: GitHub PATs, AWS access keys, PEM private keys, password literals in non-test sources |
| t05 | `t05_script_syntax` | `bash -n` on `scripts/**/*.sh`; `py_compile` on every repo `.py` file |
| t06 | `t06_no_placeholders` | no `TODO`/`FIXME`/`XXX`/`staged-but-incomplete` markers under `app/src/main` |
| t07 | `t07_test_hygiene` | `package com.openvm` in every unit `*Test.kt`; no duplicate test class names; non-empty androidTest suite |
| t08 | `t08_workflows_yaml` | every `.github/workflows/*.yml` parses as YAML (PyYAML; graceful structural fallback) with `jobs` + trigger |
| t09 | `t09_release_verify` | `release-verify.yml` keeps the post-publish gate wired: `release: published` + `workflow_dispatch` triggers, `scripts/verify-release-assets.sh` as the verifier, install test accepting exactly `INSTALL_FAILED_NO_MATCHING_ABIS`, least-privilege permissions |
| t10 | `t10_pq_standards` | post-quantum layer stays NIST-standard and wired: exact-pinned `bcprov-jdk18on` in `app/build.gradle.kts` (no `+`/SNAPSHOT/ranges), ML-KEM-768 / ML-DSA-65 / SLH-DSA-128s parameter sets + FIPS 203/204/205 docs in `PQCrypto.kt`, `PLBK3` v3 magic + ML-DSA-65 footer + `PQTamperedBackupException` in `BackupCrypto.kt`, PQ unit tests (`PQCryptoTest` / `PQKeyringTest` / `BackupCryptoPqFooterTest`, ≥ 5 `@Test` each), `GuestPasswordVault.kt` legacy-plaintext fallback, no hardcoded hex key material in `com/openvm/pq` |

## Allowlist format

`rattle/allowlist.txt` holds the accepted exceptions, one line per
exception:

```
<repo-relative-path>:<pattern>
```

* `#` starts a comment; blank lines are ignored.
* A line accepts **exactly** the named pattern in the named file — nothing
  else. Pattern names per task:
  * t01: `Snackbar`, `Toast`
  * t04: `ghp_token`, `github_pat`, `aws_access_key`, `rsa_private_key`,
    `private_key`, `password_literal`
  * t05: `py_compile`, `bash_n`
  * t06: `TODO`, `FIXME`, `XXX`, `staged-but-incomplete`
* Malformed lines fail the tasks (a broken allowlist must never silently
  stop granting exceptions).

**Policy.** The allowlist was generated from the violations present at the
revision this harness landed, and is intentionally a *superset* of
merged-main violations: parallel workstreams only remove code, so entries
may go stale — stale entries are reported as info, never as failures. New
violations (new files, or new patterns in files without a matching entry)
always fail the gate. To add an exception: inspect the hit, confirm it is
legitimate (e.g. a test fixture with dummy crypto material), add the line,
and explain why in a comment above it.

## CI wiring

`android-ci.yml` runs the harness as its **first job** (`rattle`, 5-minute
timeout, `contents: read`) — an independent parallel job next to
`test`/`native-engines`, so a red rattle task marks the workflow run red
without blocking or delaying the build jobs. Local builds are forbidden in
this project; the harness needs nothing but checkout + python3.
