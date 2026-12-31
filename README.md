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
- **Post-quantum security** — NIST-standardized ML-KEM-768, ML-DSA-65 and SLH-DSA-128s (FIPS 203/204/205) protect guest passwords and environment backups (see below).

### Session identity modes

When you create a container you choose the identity the guest runs as: a **regular user
with sudo**, **root**, or a **restricted user**. The regular-user mode keeps desktops
comfortable while still allowing package management; root is there for workflows that
truly need it; the restricted user is the safest choice for handing an environment to
someone else. The choice applies to both terminal and desktop sessions of that container.

### Clone & move environments

Any installed container can be cloned from its card — the copy includes the guest
filesystem and the container's settings, so you can experiment safely or stage a second
environment from a known-good state. Environments move between devices as `.ovbk`
archives exported through the Android file picker; set a password during export to encrypt
the archive (AES-256-GCM). Importing an archive always creates a new container and never
wipes existing ones.

### Sessions that survive swipe-away

The **Keep sessions running in background** toggle (Settings → Data & permissions, on by
default) keeps terminal and desktop sessions alive after you leave the app — swiping the
app away from Recents no longer kills your shells, so long-running jobs (builds, downloads,
`apt upgrade`) keep going. While a session runs, a persistent notification shows what is
live (e.g. "Debian · terminal only") with a **Terminate** action to stop everything
cleanly. Turn the toggle off to return to the classic behavior where leaving the app ends
the session.

### Post-quantum security (NIST FIPS 203 / 204 / 205)

In August 2024 NIST finalized the first post-quantum cryptography standards. A future
large quantum computer would break the classical crypto protecting data captured today
("harvest now, decrypt later"), so OpenVM already guards its longest-lived secrets —
guest account passwords and environment backups — with the three finalized standards:

| Standard | Algorithm | Where OpenVM uses it |
| --- | --- | --- |
| **FIPS 203** | ML-KEM-768 (Kyber) | Key encapsulation: with HKDF-SHA256 and AES-256-GCM as a KEM-DEM hybrid it seals the wizard-chosen guest account password at rest, bound to its container id. |
| **FIPS 204** | ML-DSA-65 (Dilithium) | Digital signatures: password-protected backups get an authenticity footer carrying the signer's public key and a signature over the encrypted stream's SHA-256, so any device can verify a backup's origin. |
| **FIPS 205** | SLH-DSA-128s (SPHINCS+) | Hash-based signatures: self-certifies the per-device keyring, so tampering with stored key files is detected. |

Implementation notes:

- The algorithms ship via **Bouncy Castle** (`org.bouncycastle:bcprov-jdk18on`), **pinned
to an exact version** (currently 1.86, aligned with Robolectric's bc-jdk18on-bom so the unit-test runtime never resolves a different bcprov) — the PQ code and its tests are verified against
that exact jar. Only the lightweight API is used (direct class references, no JCE
provider registration), so it coexists with Android's platform "BC" provider.
- A **per-device keyring** lives in app-private storage: keys are generated on the
device at first use, public halves are re-derived from deterministic seeds (corrupted
public-key files self-heal), and all writes are atomic.
- **Backward compatibility**: v1/v2 backups restore unchanged; guest passwords stored
as plaintext by older versions still load and are upgraded to sealed form on the next
write; if PQ crypto is unavailable on a device, the affected feature degrades to the
previous behavior instead of failing. A backup whose signature footer fails verification
is refused.
- **Settings → Post-Quantum Security** shows per-algorithm status and runs a runtime
self-test (known-answer-style roundtrips for all three standards).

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
| JDK | **21** (AGP 9.5 lint requires Java 21 APIs) |
| Android SDK | API 37.2 platform (`android-37.2`) + matching Build-Tools |
| Android NDK | 28.2.13676358 |
| CMake | 3.22+ |

The Gradle wrapper (Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0) is included.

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

## Google Play Protect warning

OpenVM ships as a self-signed APK from GitHub Releases. When you sideload it, Google Play
Protect may warn that it "doesn't recognise this app's developer" or label it an
"unsafe app". **This is not a malware finding** — it is a reputation heuristic: Play
Protect has no install history for an unknown developer signature, so it flags any
sideloaded APK it cannot vouch for.

If you trust the source, you can continue:

1. Tap **More details** on the Play Protect dialog.
2. Tap **Install anyway (unsafe)** (wording varies between Android versions).
3. The installation completes normally.

If your dialog offers no such option, you can temporarily disable the scanner: open the
**Play Store**, tap your **profile icon → Play Protect → the settings gear**, turn off
**Scan apps with Play Protect**, install OpenVM, and **turn the scanner back on** —
leaving Play Protect disabled is not recommended.

Before installing, verify what you downloaded:

- Compare the file's **SHA-256** checksum against `checksums.txt` on the
  [release page](https://github.com/glimmora/OpenVM/releases)
  (`sha256sum OpenVM_<version>_arm64-v8a.apk`).
- For third-party proof, upload the APK to [VirusTotal](https://www.virustotal.com) and
  check the report yourself.

The long-term fix is on the project side: registering the release signing identity via
[Android developer verification](https://developer.android.com/developer-verification)
and/or publishing OpenVM on Google Play so Play Protect can recognise the developer.

## Permissions

OpenVM requests only what it really needs — no storage permission, no location, no
telephony. Backup/restore and file import/export use the Android system file picker
(SAF), so the app never needs access to your files.

| Permission | Why it is needed |
| --- | --- |
| `INTERNET` | Downloads of distro rootfs images and GPU drivers |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` / `FOREGROUND_SERVICE_SPECIAL_USE` | Background container install and backup/restore (`dataSync`); session keep-alive and the embedded X server (`specialUse`) |
| `POST_NOTIFICATIONS` | Install progress and the persistent session notification (runtime request on Android 13+) |
| `WAKE_LOCK` + `ACCESS_WIFI_STATE` | PARTIAL wake locks keep long installs and sessions running with the screen off; a WifiLock keeps the Wi-Fi radio up during downloads |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Optional Doze exemption so long installs finish with the screen off |
| `VIBRATE` | Haptic feedback on UI touches |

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
| [Android Release](.github/workflows/android-release.yml) | push to `main`, `v*` tags | Signed release APKs split per ABI — `OpenVM_<version>_arm64-v8a.apk` + `OpenVM_<version>_universal.apk`; rolling `latest` prerelease on `main`, official releases on `v*` tags; forks without signing secrets produce `-debugsigned` builds |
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
