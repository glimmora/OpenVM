# Contributing to OpenVM

Thanks for your interest in improving OpenVM! Issues and pull requests are both welcome
at [glimmora/OpenVM](https://github.com/glimmora/OpenVM).

## Prerequisites

- **JDK 21** (the Android Gradle Plugin 9.3 lint task requires Java 21 APIs)
- Android SDK: API 36 + matching Build-Tools
- Android NDK **28.2.13676358** and CMake 3.22+ (only needed when native code changes
  or when you touch `app/src/main/cpp/` / `display/`)
- The Gradle wrapper (Gradle 9.5, Kotlin 2.3.21) is bundled — no local Gradle install required

## Build & test

```bash
./gradlew :app:testDebugUnitTest   # 596 JVM/Robolectric unit tests — run before every PR
./gradlew :app:lintDebug           # Android lint
./gradlew assembleDebug            # debug APK (app + display native modules)
```

A plain `assembleDebug` works **without** any prebuilt native engines — they are only
needed for on-device runtime features (see the README's "Native runtime engines"
section). Instrumented tests run on CI; locally you can use
`./gradlew :app:connectedDebugAndroidTest` with a device or emulator attached.

## Code style

- Kotlin style is enforced with **ktlint** (pinned 1.5.0) configured through the root
  [`.editorconfig`](.editorconfig) — 4-space indent, LF line endings, trimmed trailing
  whitespace.
- The **Android CI** auto-format job runs `ktlint --format` on every push to `main`
  and commits fixes directly, so style nits never block a review. Running
  `ktlint --format` locally before pushing keeps CI history clean.
- Keep new public APIs testable; the unit suite lives in `app/src/test/kotlin/`.

## Workflow overview

| Workflow | Trigger | Purpose |
| --- | --- | --- |
| Android CI | push + PR | unit tests, lint, debug build artifact, ktlint auto-format on `main` |
| Android E2E | push to `main` | instrumented smoke tests on an API 30 x86_64 emulator |
| Android Release | push to `main`, `v*` tags | signed per-ABI release APKs |
| Build container images | manual (workflow_dispatch) | build + publish rootfs images and update `manifest.json` |
| Build Turnip (DRI3) | manual (workflow_dispatch) | rebuild Adreno GPU driver tarballs |

## Adding a container image combo

Container images are built by CI, not by hand:

1. Open **Actions → Build container images → Run workflow**.
2. Pick the distro(s) (`debian,ubuntu,kali,alpine,archlinux,artix,fedora,void,opensuse`
   or `all`) and the desktop environment; leave `publish` enabled.
3. The workflow chroot-builds the rootfs on a public arm64 runner, uploads the
   unencrypted `.tar.gz` to the release and upserts the entry in repo-root
   [`manifest.json`](manifest.json) via [`tools/catalog.py`](tools/catalog.py).
4. Debian and Ubuntu are first-class; for other distros a red job usually means a
   package-name mismatch — fix the package list in the workflow and re-run.

## Pull request expectations

- CI must be **green**: unit tests, lint and the debug build (E2E runs on `main`).
- One logical change per PR, with a short description of user-facing behavior.
- Don't commit prebuilt native binaries (`*.so`, `*.tar`, `*.tar.gz` are gitignored) —
  link to build instructions instead.
- A DCO sign-off is **not** required.

Questions or ideas? Open an issue first for anything larger than a typo fix.
