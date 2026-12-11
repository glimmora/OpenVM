# Changelog

All notable changes to this project are documented in this file.

## [Unreleased]

### Releases

- Release APKs now take their **version name from `v*` tags**: tagging `v1.1.0` produces
  APKs named and versioned `1.1.0` (via the new `OPENVM_VERSION_NAME` build override).
  Rolling builds keep the `1.0.<commit count>` scheme; `versionCode` stays the commit
  count in both cases.
- Releases are now **gated on the unit-test suite** — `:app:testDebugUnitTest` runs in
  `android-release` before `assembleRelease`, so a red test fails the release before
  the expensive R8 build starts.

### CI/CD

- **Android CI** hardening: `paths-ignore` on pushes for docs/license/turnip/manifest
  churn (same list as the release workflow), per-job timeouts (20 min test and build,
  10 min auto-fix), and a ktlint auto-fix job that now also formats `a11y-fix-plugin`,
  stages only the formatted directories, fails on unfixable violations instead of
  silently swallowing them, and retries pushes with a fetch + rebase (up to 3 attempts).

### Cleanup

- Removed the orphaned free-tier session-limit remnants: the countdown chip and its
  threshold/format helpers had no production callers. The shared alert-phase ladder
  (`SessionLimitPillPhase` + colour/width helpers + `SessionAwarePillHandle`) used by
  the low-RAM pill stays, along with its width test.
- Deleted the empty `MainActivityDailyLimit` placeholder and the stale
  "resValue" comment on the app-name string; the container-catalog error text now
  points at the **Build container images** workflow instead of the long-gone
  "Releases dashboard".

## [1.0.0] — 2026-12-12

First release under the OpenVM name.

### Rebrand

- Full rebrand to **OpenVM** — application id `com.openvm`, new name, iconography and
  package structure across the app, build scripts, CI and documentation.
- Every trace of the former upstream identity was removed from user-facing surfaces;
  legacy container backups (`.plbk`) remain readable for existing users.

### 100% free

- All monetization scaffolding was removed: no ads, no tracking, no subscriptions,
  no in-app purchases.
- Every distribution, desktop environment and feature is unlocked for all users;
  diagnostics are computed and stored on-device only.

### Public container image pipeline

- Container images are now public, **unencrypted** `.tar.gz` archives published to
  GitHub Releases, replacing the former encrypted delivery pipeline.
- The repo-root `manifest.json` (schema 1) catalogs every image with its `sha256`;
  the app fetches it via the GitHub Contents API and verifies checksums before unpacking.
- New **Build container images** workflow: rootfs images are built in a native
  aarch64 chroot on public arm64 runners. Debian and Ubuntu are first-class;
  all other distros are best-effort.
- New backup format `.ovbk` (optionally password-protected with AES-256-GCM);
  legacy `.plbk` archives remain readable.

### CI/CD

- **Android CI** (push + PR): 596 JVM/Robolectric unit tests, `lintDebug`,
  `assembleDebug` artifact upload, and a ktlint auto-format job that commits style
  fixes on `main`.
- **Android E2E** (push to `main`): instrumented tests on an API 30 x86_64 emulator.
- **Android Release**: automatic **signed** APKs split per ABI
  (`OpenVM-<version>-arm64-v8a-release.apk` plus a universal build). Pushes to `main`
  publish a rolling `latest` prerelease; `v*` tags publish official releases. Forks
  without the signing secrets fall back to `-debugsigned` builds.
- **Build Turnip (DRI3)** workflow: rebuilds lfdevs Turnip with DRI3 enabled,
  per distro family, for Adreno GPU acceleration.
- Dependabot keeps Gradle dependencies and GitHub Actions versions current (weekly).

### Quality

- 16 KB page alignment enforced across all native builds for Android 15+ kernels.
- Accessibility fixes applied through a Gradle bytecode-transform plugin
  (`a11y-fix-plugin`).
- Codebase kept ktlint-clean via `.editorconfig` and the CI auto-format job.
