# OpenVM Native Engines

This document is the contract between the CI native pipeline (the four
`scripts/*.sh` below), the Gradle/CMake build, and the app runtime. Every
engine is **built or fetched from a pinned upstream revision** on each CI run —
nothing prebuilt is committed to the repo (`*.so` is git-ignored), and
`scripts/verify-apk-native.sh` gates the final APK.

## Component map

| Component (APK path) | Requirement | Provided by | Upstream pin |
| --- | --- | --- | --- |
| `lib/arm64-v8a/libproot.so` | **REQUIRED** | `app/src/main/cpp/CMakeLists.txt` ExternalProject (built during the Gradle build) | `termux/proot` @ `313522956f1b189a231ae26e06b345c323eb8f44` |
| `lib/arm64-v8a/libprootloader.so` | **REQUIRED** | same ExternalProject (`src/loader/loader`, staged as `.so` so AGP packages + extracts it) | same |
| `lib/arm64-v8a/libtalloc.so.2` | required by proot's `DT_NEEDED` (not asserted by the gate) | same ExternalProject | samba talloc 2.5.0, sha256 `912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007` |
| `lib/arm64-v8a/libtoybox.so` | **REQUIRED** | `scripts/fetch-native-deps.sh` — delegates to `scripts/build-toybox.sh` (NDK clang cross-build, `android_miniconfig` + `xzcat` applet, own 16 KB gate) | `landley/toybox` tag `0.8.15` (commit `a57b091d05ec366dcd4dd737784c03761cb6a4b1`) |
| `assets/link_shim.so` | **REQUIRED** | `scripts/build-native-shims.sh` (`native/link_shim.c`) | in-repo source |
| `assets/openvm_uid_spoof.so` | **REQUIRED** | `scripts/build-native-shims.sh` (`native/openvm_uid_spoof.c`) | in-repo source |
| `assets/xbps_extract_shim.so` | **REQUIRED** | `scripts/build-native-shims.sh` (`native/xbps_extract_shim.c`) | in-repo source |
| `lib/arm64-v8a/libtawcroot.so` | OPTIONAL | `scripts/build-tawcroot.sh` (freestanding **C** build, not Rust) | `wmww/tawc` @ `30462e6943727d2d11e4a73044ead165ce9876a0` |
| `lib/arm64-v8a/libpulseaudio_exec.so` + `libprotocol-native.so` + `libpulsecommon-17.0.so` | OPTIONAL (host PulseAudio daemon) | `scripts/fetch-native-deps.sh` | Termux `pulseaudio` 17.0-5 deb, sha256 `4e110e32007fee5aaf67cfa2f35ae67c11ed53f45da857d0def426e2ca66f8c8` |
| `assets/module-native-protocol-tcp.so`, `assets/module-aaudio-sink.so` | OPTIONAL (guest audio via host PA) | `scripts/fetch-native-deps.sh` (extracted from the pulseaudio deb) | same |
| `lib/arm64-v8a/libdbus-1.so` | OPTIONAL (PA daemon dep) | `scripts/fetch-native-deps.sh` | Termux `dbus` 1.16.6 deb, sha256 `7fdc2d7891b80504808e762e010aff221555f7e7b66ad89b3a19e56add490e1b` |
| `lib/arm64-v8a/libapk.so` | OPTIONAL (Alpine guest staging) | **not provided** — termux-main does not package apk-tools; script prints a documented SKIP | — |

Runtime behavior is always graceful when OPTIONAL engines are absent
(`ProotBinary` falls back to classic proot, `HostPulseAudioServer.startDaemon`
returns false, `TawcrootAlpineSupport` logs and uses the in-guest apk).

## CI pipeline (exact invocations)

CI (the workflow, owned by the CI agent) sets `ANDROID_NDK_HOME`/`ANDROID_NDK`
(NDK 28.x, host linux x86_64) and runs:

```bash
bash scripts/build-native-shims.sh   --out out/native        # -> out/native/assets/*.so (3 shims)
bash scripts/fetch-native-deps.sh    --out out/native --allow-missing
#  -> out/native/jniLibs/arm64-v8a/libtoybox.so   (REQUIRED; fetch/build failure = exit 1
#     even with --allow-missing) + optional pulse/dbus outputs
if [ -f scripts/build-tawcroot.sh ]; then
    bash scripts/build-tawcroot.sh  --out out/native --allow-missing
fi
```

…then stages outputs into the AGP source sets and builds:

```bash
cp -a out/native/jniLibs/arm64-v8a/. app/src/main/jniLibs/arm64-v8a/
cp -a  out/native/assets/.           app/src/main/assets/
./gradlew :app:assembleRelease
bash scripts/verify-apk-native.sh app/build/outputs/apk/release/app-release.apk
```

The proot/talloc/libprootloader trio is **not** in `out/native` — it is built
by the normal Gradle build through `app/src/main/cpp/CMakeLists.txt`
(ExternalProject) directly into `app/src/main/jniLibs/arm64-v8a/` while the
APK assembles. So the `native-engines` CI artifact carries toybox + shims +
optional engines only; the **APK-level** gate (`verify-apk-native.sh`) is
what proves all six REQUIRED entries end up in the shipped APK.

CI note for the unit-test jobs: CI runs `:app:testDebugUnitTest` **before**
staging the engines (jniLibs is empty at that point), so the test job must
set `ALLOW_EMPTY_JNILIBS=1` for `NativeElf16KbPageSizeTest` to pass in that
stage — otherwise the test correctly reports "the native pipeline did not
run". The `build`/`release` jobs stage first, so the REQUIRED-trio assertions
are enforced there end-to-end via the APK gate.

Final gate:

```bash
bash scripts/verify-apk-native.sh <path.apk>
```

* REQUIRED entries missing → **exit 1**: `lib/arm64-v8a/{libproot.so,
  libprootloader.so, libtoybox.so}` + `assets/{link_shim.so,
  openvm_uid_spoof.so, xbps_extract_shim.so}`.
* OPTIONAL entries missing → warning only.
* If `readelf` is available, every REQUIRED lib is extracted and its ELF
  `PT_LOAD` **p_align must be ≥ 16384 (0x4000)** — the Android 15+ 16 KB
  page-size rule (`0x4000` and `0x10000` both pass; smaller fails).

## 16 KB alignment — who guarantees what

* Shims, proot, toybox, terminal JNI lib: linked with
  `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`
  (`build-native-shims.sh`, CMake `OPENVM_ALIGN_LDFLAGS`, toybox `LDFLAGS`,
  `app/build.gradle.kts` `CMAKE_SHARED_LINKER_FLAGS`).
* `libprootloader.so` (freestanding static ET_EXEC) keeps lld's aarch64 default
  64 KB alignment (≥ 16 KB), same for `libtawcroot.so` (upstream Makefile
  already passes `-Wl,-z,max-page-size=16384`).
* Termux pulseaudio/dbus debs are 16 KB-aligned (verified at pin time);
  `verify-apk-native.sh` re-checks and reports.
* Unit test `NativeElf16KbPageSizeTest` asserts ≥ 16 KB for every shipped
  `.so`, requires the REQUIRED trio once jniLibs is populated, and treats an
  empty jniLibs as a failure unless `ALLOW_EMPTY_JNILIBS=1` (local forks).

## proot runtime notes

* `libproot.so` runs with `PROOT_UNBUNDLE_LOADER` compiled in but the app
  always sets `PROOT_LOADER=<nativeLibraryDir>/libprootloader.so` and
  `LD_LIBRARY_PATH=<nativeLibraryDir>` (`ProotBinary.applyHostEnv`), which also
  resolves proot's `DT_NEEDED libtalloc.so.2`.
* 32-bit ARM guests are not supported: the loader-m32 build is skipped
  (`HAS_LOADER_32BIT=` override; NDK aarch64 clang cannot compile `-m32`) and
  the app never sets `PROOT_LOADER_32`. OpenVM ships arm64-only rootfs.

## Shim build recipe (why `-nodefaultlibs`)

The three shims are LD_PRELOADed **into guest processes**, so they must not
hard-link against bionic: libc symbols (`open`, `read`, `dlsym`, …) stay
undefined and bind to the preloaded process's own libc. See the headers of
`native/link_shim.c` for the "no errno / no rename()" rules. The pins, URLs
and skip policies of every script are declared as variables at the top of
each script — bump them deliberately; nothing resolves "latest" at run time.
