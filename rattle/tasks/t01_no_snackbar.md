# t01_no_snackbar — no Snackbar/Toast usage under app/src/main

## What it verifies

No file with a `.kt`, `.java` or `.xml` extension under `app/src/main` may
contain the case-sensitive identifier fragment `Snackbar` or `Toast` — i.e.
the app must not use the `android.widget.Toast` API nor the Compose
`Snackbar`/`SnackbarHost` APIs (project convention: feedback is surfaced via
the in-app pill/dialog/UI patterns instead of transient system toasts).

## Why JUnit cannot express this

A unit test only asserts behavior of code that runs; it cannot stop a new
`Toast.makeText(...)` call from being added to a screen, and lint rules for
banned APIs are not configured in this repo (and `abortOnError=false`).

## Pass criteria

* every `(file, pattern)` hit under `app/src/main` is covered by an
  allowlist entry `rattle/allowlist.txt` (`<path>:Snackbar` or
  `<path>:Toast`);
* the allowlist contains no malformed lines.

## Allowlist policy

The allowlist was generated from the hits present on the revision the
harness landed (legacy Toast usage is being removed incrementally by other
workstreams). Sibling workstreams only remove code, so the allowlist stays a
valid superset of merged-main violations and the gate stays green; new
usages in new or existing files are NOT covered and fail the gate.
