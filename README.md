# OpenVM

[![Android CI](https://github.com/glimmora/OpenVM/actions/workflows/android-ci.yml/badge.svg)](https://github.com/glimmora/OpenVM/actions/workflows/android-ci.yml)
[![Android E2E](https://github.com/glimmora/OpenVM/actions/workflows/android-e2e.yml/badge.svg)](https://github.com/glimmora/OpenVM/actions/workflows/android-e2e.yml)
[![Android Release](https://github.com/glimmora/OpenVM/actions/workflows/android-release.yml/badge.svg)](https://github.com/glimmora/OpenVM/actions/workflows/android-release.yml)

> **Run full GNU/Linux desktops on Android — 100% free, no root.**

OpenVM is a rootless GNU/Linux environment runner for Android phones and tablets.
It installs complete Linux distributions with real desktop environments and runs them
alongside Android — no rooting, no unlocking, no repartitioning. A Kotlin + Jetpack
Compose app orchestrates rootless PRoot and tawcroot execution engines, an embedded
X server (display module based on Termux:X11/Lorie), an experimental native Wayland
compositor, native C shims, and PulseAudio audio bridging.

> ### Free & open-source
> OpenVM is **100% free**: no ads, no tracking, no subscriptions, no in-app purchases.
> Every distribution, desktop environment and feature is unlocked for everyone.
> Diagnostics are computed and kept **on your device only** — nothing is sent to any server.

## Features

- **No root required** — everything runs in userspace via PRoot (ptrace) or tawcroot (seccomp) engines.
- **Full distributions** — Debian, Ubuntu, Fedora, Kali, Alpine, Arch Linux, Artix, Void, openSUSE and more.
- **Real desktops** — XFCE, KDE Plasma, MATE, LXQt and other lightweight sessions, rendered on an Android surface.
- **Embedded X server** — the `display/` module (based on Termux:X11/Lorie) draws the guest desktop directly in the app.
- **Experimental Wayland path** — native compositor built with Rust + Smithay.
- **GPU acceleration** — Mesa/Turnip driver overlays for Adreno, plus optional libhybris bridging to the host GPU stack.
- **Audio in the guest** — PulseAudio is bridged from the host into the container.
- **Multiple containers** — several distros side by side, each with its own settings, terminal sessions and stats.
- **Backups** — save and restore containers as portable `.ovbk` archives (optionally password-protected with AES-256-GCM); older `.plbk` backups remain readable.

## Repository structure

```
├── app/                  # Android app (Kotlin + Jetpack Compose, package com.openvm)
│   ├── src/main/kotlin/  # App logic: containers, terminal emulator, GUI sessions, backup
│   ├── src/main/cpp/     # terminal.cpp — built by Gradle via CMake/NDK
│   ├── src/main/jniLibs/ # Prebuilt native engines (NOT committed — see below)
│   └── src/main/assets/  # Shims, fonts, icons, libhybris tarball
├── display/              # Embedded X server module (Termux:X11/Lorie-based, CMake)
├── a11y-fix-plugin/      # Gradle bytecode-transform plugin for accessibility fixes
├── native/               # C sources for the preload shims (buildable from this repo)
├── turnip/               # Turnip (DRI3) patches for Adreno GPU driver rebuilds
├── tools/                # catalog.py — manifest.json helper for the image pipeline
├── manifest.json         # Container image catalog consumed by the app
├── build.gradle.kts      # Root build configuration
└── settings.gradle.kts   # Module settings
```

## Getting started

### Requirements

| Tool | Version |
| --- | --- |
| JDK | **21** (AGP 9.3 lint requires Java 21 APIs) |
| Android SDK | API 36 + matching Build-Tools |
| Android NDK | 28.2.13676358 |
| CMake | 3.22+ |

The Gradle wrapper (Gradle 9.5, AGP 9.3.0, Kotlin 2.3.21) is included.

### Run the unit tests

```bash
./gradlew :app:testDebugUnitTest   # 596 JVM/Robolectric tests
```

### Build a debug APK

```bash
./gradlew assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

### Build a release APK

```bash
./gradlew assembleRelease
# → app/build/outputs/apk/release/
```

## Native runtime engines

**The prebuilt native engines are intentionally not committed to this repo** (see
`.gitignore`). The app **builds fine without them**, but runtime features — distro
install, GUI sessions, audio — require them to be built from source and placed in the
locations below.

All native shared libraries must be built with **16 KB page alignment**
(`-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`) for Android 15+ kernels.

### In-repo C shims — build with NDK clang

```bash
# $HOST_TAG is darwin-x86_64 on macOS or linux-x86_64 on Linux
CC=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST_TAG/bin/aarch64-linux-android34-clang
ALIGN="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"

# 1. link_shim — translates hardlink/symlink syscalls so dpkg/xbps succeed under PRoot
$CC -shared -fPIC -O2 -nodefaultlibs $ALIGN -o liblink_shim.so native/link_shim.c

# 2. uid_spoof — reports non-root IDs to guest GUI apps to silence "Root Instance" banners
$CC -shared -fPIC -O2 -nodefaultlibs $ALIGN -o libopenvm_uid_spoof.so native/openvm_uid_spoof.c

# 3. xbps_extract_shim — drops libarchive secure-symlink flags for Void Linux xbps-install
$CC -shared -fPIC -O2 -nodefaultlibs $ALIGN -o xbps_extract_shim.so native/xbps_extract_shim.c
```

Copy the results into `app/src/main/assets/` as `link_shim.so`, `openvm_uid_spoof.so`
and `xbps_extract_shim.so` — the app deploys them into the guest at `/usr/lib/`.

### External components — build from their own sources

| Component | Purpose | Build pointer |
| --- | --- | --- |
| PRoot + loader (`libproot.so`, `libprootloader.so`) | ptrace-based rootless engine | [termux-packages](https://github.com/termux/termux-packages): `./build-package.sh -a aarch64 proot` |
| tawcroot (`libtawcroot.so`) | seccomp-based engine | [wmww/tawc](https://github.com/wmww/tawc): `cargo ndk --target aarch64-linux-android --platform 34 build --release` |
| Wayland compositor (`libwayland_compositor.so`) | experimental native compositor (Rust + Smithay) | `RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384" cargo ndk -t arm64-v8a -p 34 build --release` |
| PulseAudio (`libpulseaudio_exec.so` + libs) | host audio daemon | [termux-packages pulseaudio](https://github.com/termux/termux-packages/tree/master/packages/pulseaudio) build |
| Toybox, D-Bus, apk-tools (`libtoybox.so`, `libapk.so`, `libdbus-1.so`, …) | guest utilities | termux-packages builds |
| libhybris | bridges guest GL calls to host Android GPU drivers | [wmww libhybris fork](https://github.com/libhybris/libhybris) → package as `app/src/main/assets/libhybris/arm64-v8a.tar` |
| Mesa / Turnip | guest GPU driver overlays | downloaded at runtime from [lfdevs/mesa-for-android-container](https://github.com/lfdevs/mesa-for-android-container) releases; DRI3 rebuilds come from this repo's Turnip workflow |

### Placement summary

| Artifact | Destination |
| --- | --- |
| `libproot.so`, `libprootloader.so`, `libtawcroot.so`, `libwayland_compositor.so` | `app/src/main/jniLibs/arm64-v8a/` |
| PulseAudio daemon + codec libs | `app/src/main/jniLibs/arm64-v8a/` (sink modules → `app/src/main/assets/`) |
| `libtoybox.so`, `libapk.so`, D-Bus and helper libs | `app/src/main/jniLibs/arm64-v8a/` |
| Shim libraries (above) | `app/src/main/assets/` |
| libhybris tarball | `app/src/main/assets/libhybris/arm64-v8a.tar` |

## Container images & catalog

- Prebuilt rootfs images are published as **GitHub Release assets**:
  `openvm-<distro>-<desktop>-aarch64-<version>.tar.gz` — **unencrypted** public archives.
- The catalog is [`manifest.json`](manifest.json) (schema 1), also available at
  `https://raw.githubusercontent.com/glimmora/OpenVM/main/manifest.json`. The app
  fetches it through the GitHub Contents API and verifies each image `sha256` before
  unpacking into app storage.
- **To add a distro/desktop combo:** run the **Build container images** workflow
  (workflow_dispatch) with the desired distro(s) and desktop. It installs packages
  in a native aarch64 chroot on a public arm64 runner, publishes the image and updates
  `manifest.json` automatically. Debian and Ubuntu are maintained first-class; other
  distros are best-effort.
- GPU driver tarballs are rebuilt on demand by the **Build Turnip (DRI3)** workflow
  (see [`turnip/README.md`](turnip/README.md)).
- Container backups use the `.ovbk` format; legacy `.plbk` archives remain readable.

## CI/CD

All pipelines run on GitHub Actions' free public runners.

| Workflow | Trigger | What it does |
| --- | --- | --- |
| [Android CI](.github/workflows/android-ci.yml) | push + PR | 596 JVM/Robolectric unit tests, `lintDebug`, `assembleDebug` artifact; ktlint auto-format job commits style fixes on `main` |
| [Android E2E](.github/workflows/android-e2e.yml) | push to `main` | Instrumented tests (`connectedDebugAndroidTest`) on an API 30 x86_64 emulator |
| [Android Release](.github/workflows/android-release.yml) | push to `main`, `v*` tags | Signed release APKs split per ABI — `OpenVM-<version>-arm64-v8a-release.apk` + universal; rolling `latest` prerelease on `main`, official releases on `v*` tags; forks without signing secrets produce `-debugsigned` builds |
| [Build container images](.github/workflows/build-images.yml) | manual | Chroot-built rootfs images published to Releases + `manifest.json` |
| [Build Turnip (DRI3)](.github/workflows/build-turnip.yml) | manual | Rebuilds lfdevs Turnip with DRI3 enabled, per distro family |

Dependabot opens weekly update PRs for Gradle dependencies and GitHub Actions.

## Acknowledgements

OpenVM stands on the shoulders of outstanding open-source projects:

- **[PRoot](https://github.com/termux/proot)** — user-space `chroot` and syscall translation engine (GPL-2.0).
- **[proot-distro](https://github.com/termux/proot-distro)** — rootfs bootstrap sources for many distributions.
- **[Termux](https://github.com/termux/termux-packages)** — packaging infrastructure; PulseAudio, D-Bus, toybox and related aarch64 builds.
- **[Termux:X11 / Lorie](https://github.com/termux/termux-x11)** — embedded X server, input handling and Android surface used by the `display/` module.
- **[X.Org](https://www.x.org)** — X server, libX11, pixman, xkb and related libraries vendored under `display/`.
- **[tawc / tawcroot](https://github.com/wmww/tawc)** — high-performance seccomp-based rootless execution engine.
- **[Smithay](https://github.com/Smithay/smithay)** — Wayland compositor toolkit for the experimental native Wayland path.
- **[Mesa & Turnip](https://github.com/lfdevs/mesa-for-android-container)** — guest GPU drivers and acceleration overlays for Adreno.
- **[Toybox](http://landley.net/toybox)** — command-line utilities used for extraction and guest setup.
- **[PulseAudio](https://www.freedesktop.org/wiki/Software/PulseAudio/)** — host audio daemon bridged into the guest.
- **[D-Bus](https://www.freedesktop.org/wiki/Software/dbus/)** — session/system bus used by desktop environments.
- **[libhybris](https://github.com/libhybris/libhybris)** — stock-Android GPU driver translation (wmww fork).
- **[Nerd Fonts](https://github.com/ryanoasis/nerd-fonts)** — patched terminal fonts and symbol fallbacks bundled in the app.

## License

This project is licensed under the **GNU General Public License v2.0 (GPL-2.0)** — see
[`LICENSE`](LICENSE).
