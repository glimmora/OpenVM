# t02_apk_naming — release asset naming + publish-gate contract

## What it verifies

Static, exact-content and ordering assertions on
`.github/workflows/android-release.yml`:

1. **Asset naming** — the collect/rename step builds
   `OpenVM_${VERSION_NAME}_${abi}${SUFFIX}.apk`, where the ABI is literally
   `arm64-v8a` or `universal`, and `SUFFIX` is `-debugsigned` **only** when
   the signing secrets are absent (fork builds must be recognizable).
2. **versionName logic** — `v*` tag builds use the tag name minus the
   leading `v`; everything else uses `1.0.<git commit count>`;
   `versionCode` is always the git commit count.
3. **Gates before publish, in order** — REQUIRED-native-engines check
   (`scripts/verify-apk-native.sh` on every APK) → collect/rename →
   apksigner signature verification on the exact staged files → publish.
   A stripped or unsigned APK can never reach a GitHub Release.
4. **Rolling "latest" prerelease** — deleted including its tag
   (`gh release delete --cleanup-tag`) and recreated; never a conflict with
   tag releases.
5. **Image-tag safety** — an existing release that already carries foreign
   (non-`OpenVM_*.apk`) assets, e.g. container-image `*.tar.gz` bundles,
   is left completely untouched.
6. Checksums (`checksums.txt`) are generated for the renamed assets and
   uploaded together with them.

## Pass criteria

All required substrings are present in the workflow file and the
gate ordering chain holds. No allowlist entries.
