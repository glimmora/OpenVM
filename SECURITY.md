# Security Policy

## Supported versions

| Version | Supported |
| --- | --- |
| Latest release (see [Releases](https://github.com/glimmora/OpenVM/releases)) | ✅ |
| Older releases / rolling `latest` prerelease | Best effort — please test on the latest build before reporting |

Security fixes are shipped with the next release; the rolling `latest` prerelease
tracks `main` and always contains the most recent fixes.

## Reporting a vulnerability

Please do not open a public issue for anything that may be exploitable.

1. **Preferred:** use GitHub's private vulnerability reporting — go to
   <https://github.com/glimmora/OpenVM/security/advisories> and click
   *Report a vulnerability* (if enabled for this repository).
2. **Fallback:** open a regular issue at
   <https://github.com/glimmora/OpenVM/issues> clearly marked **[security]**, without
   exploit details, and wait for a maintainer reply before sharing more.

Please include: the OpenVM version (from Settings → About), Android version, device
model, reproduction steps, and relevant logs. Reports are triaged as promptly as
maintainer availability allows.

## Scope

In scope:

- The Android app (`app/`, package `com.openvm`), the display module (`display/`),
  native shims (`native/`), the accessibility Gradle plugin (`a11y-fix-plugin/`),
  CI workflows and the container image pipeline in this repository.
- The app's handling of downloaded artifacts: catalog parsing, checksum verification,
  archive extraction, backup/restore crypto.

Out of scope:

- Vulnerabilities in third-party engines and libraries (PRoot, tawcroot, PulseAudio,
  Mesa/Turnip, libhybris, …) — report those upstream.
- Issues inside a downloaded GNU/Linux rootfs (distro packages) — report those to the
  respective distribution.
- Device-level or Android platform vulnerabilities.

## Security model

- **Rootless by design.** Containers run entirely in userspace through PRoot
  (ptrace-based syscall translation) or tawcroot (seccomp filters). No root, no
  unlocked bootloader, no kernel interfaces are used.
- **Android app sandbox.** Guest processes run under the app's Android UID; the
  container rootfs, backups and settings live in app-private storage on your device.
- **No network telemetry.** OpenVM contains no ads, no analytics and no crash
  reporting to any server. Diagnostics are computed and displayed on-device only.
- **Verified downloads.** The only network traffic is to GitHub over HTTPS: the
  container image catalog (`manifest.json`, fetched via the GitHub Contents API),
  release images and GPU driver tarballs — each verified against its published
  `sha256` before extraction. Archive extraction is hardened against path traversal
  (`tar -C` extraction with path-safety checks).
- **Public, unencrypted images.** Published rootfs images are plain public archives
  — treat their contents as you would any distro image. For personal data, use
  container backups (`.ovbk`), which support password protection with AES-256-GCM.
