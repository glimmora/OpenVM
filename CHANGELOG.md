# Changelog

All notable changes to this project are documented in this file.

## [1.14.0] — 2027-01-03

### Features

- **Background operations engine** — large guest batches (Install / Remove
  software, Desktop Install / Remove) no longer run inside the sheet's
  coroutine scope. They are enqueued into a persistent operation engine
  (`com.openvm.ops`) that executes them app-scoped with one worker per
  environment (dpkg-safe serialization) and at most two concurrent guest runs
  app-wide, so dismissing the sheet, switching apps or turning the screen off
  never kills a batch halfway anymore.
- **Realtime progress everywhere** — every running operation streams its
  package-manager output through the engine: the Software and Desktop sheets
  show a live progress bar (determinate when the pm prints n/m counters —
  pacman / apk / dnf / zypper; indeterminate otherwise), the latest pm line
  as status, and the full log tail; re-opening a sheet mid-run reattaches to
  the live stream instantly.
- **Foreground-service notifications** — while operations run, a silent
  ongoing notification shows the current batch, its progress and a **Cancel**
  action; each batch posts a completion ("✓") or failure ("!") notification
  on a separate alert channel when it ends, even with the app in the
  background. A partial wake lock + Wi-Fi lock keep downloads alive with the
  screen off.
- **Resume after interruption** — operations persist to disk (atomic per-op
  JSON with a 5-second heartbeat). If the process dies mid-batch, the next
  app start re-queues everything found queued/running (guest package
  managers are idempotent — finished packages resolve to quick no-ops), the
  sticky service restarts, and a Home card offers **Resume all** for
  anything that stopped without a verdict.
- **Home → BACKGROUND OPS card + operations sheet** — a new Home surface
  lists active operations (icon, title, environment, phase, progress, cancel)
  and interrupted ones (Resume all / Dismiss all); "View all" opens a full
  sheet with per-operation log, attempt counts, retry, dismiss and
  clear-finished. Failed batches can also be retried straight from the
  Software / Desktop sheets.
- **Cancel that actually kills** — cancelling a running batch now destroys
  the guest proot process tree (proot ptraces its children, so the tree dies
  with it) and lands the operation on CANCELLED instead of a phantom failure.

### Engineering

- `OperationEngine` core is pure JVM (temp-dir store, injected clock, fake
  executors) with 26 new unit tests covering queue serialization, dedupe,
  cancel-queued/cancel-running, retry, resume-after-restart, log streaming,
  progress parsing for every supported pm output format, and atomic store
  round-trips.
- `ProotRunner` gains a companion-level rootfs→process registry with
  `destroyActiveProcessForRootfs` for engine-driven cancellation; the
  instance-level `activeProcess` field is untouched.

## [1.13.0] — 2027-01-02

### Features

- **Distribution search + family filter chips** — the flat 41-distro list
  gains a search field (name / id / description, case-insensitive) and
  horizontally scrollable package-family chips (All · Debian · Arch · RPM ·
  SUSE · Alpine · Independent). Families follow the package-manager lineage,
  so Kali and Parrot sit under Debian, Manjaro and Omarchy under Arch.
  SOON preview cards only render while no filter is active.
- **Live SSH services panel** — the software sheet's OpenSSH card becomes a
  services panel: a RUNNING / STOPPED / UNKNOWN state chip probed through the
  guest (`pidof sshd` via proot), **Start service / Stop service** buttons
  (stopping keeps the autostart marker — that is what uninstall is for), and
  copy-to-clipboard for both connect routes: `ssh user@<phone-ip> -p 8022`
  over Wi-Fi and `adb reverse tcp:8022 tcp:8022` + `ssh user@127.0.0.1
  -p 8022` from a PC over USB.
- **Desktop changes get a safety net** — Install / Remove in the kebab
  Desktop sheet now open a confirmation dialog with a *Create a safety
  backup first (.ovbk)* checkbox (default on for Remove). The snapshot
  streams through the normal export pipeline into app-private storage (one
  per container, older ones pruned); the desktop change only starts after
  the backup finishes, and a failed backup cancels the change entirely. A
  SAFETY BACKUP card on the same sheet offers **Restore as new environment**
  and **Delete**. Switching desktops (**Use**) stays one-tap.
- **Diagnostics → Storage** — opening Diagnostics from an environment's kebab
  menu now shows a Storage card: recursive root-filesystem size with
  re-measure, and a **Clean caches** button that runs the distro's package
  cache clean (apt / pacman / dnf / yum / apk / zypper / xbps) in one guest
  call and reports the reclaimed bytes. Clean commands never touch `/home`
  or installed packages.
- **Update banner** — the Home deck checks GitHub `releases/latest` at most
  once per 24 h (cached in preferences, silent offline) and shows a
  dismissible *UPDATE AVAILABLE* card when the newest tag sorts above the
  installed version, linking straight to the release page.

### Fixes

- **DISPLAY_SCALE slider now reaches the session** — `loadSettings()` pinned
  the viewer zoom to 100%, so the `OPENVM_SCALE` handed to Wayland sessions
  and the guest environment was always 1.0 no matter what the Global /
  Container DISPLAY_SCALE slider said. The Lorie `displayScale` preference
  is now read through `readDisplayScalePct()`; guest toolkit DPI stays 1× by
  design (viewer-side zoom only).

## [1.12.0] — 2027-01-02

### Features

- **Kebab → Desktop (Change / Install / Remove)** — every environment card's
  kebab menu gains a Desktop entry that opens a desktop manager sheet: switch
  the session desktop to any installed one (**Use**), install another desktop
  through the distro's package manager and make it active (**Install**), or
  uninstall a non-active desktop (**Remove**). Package lists mirror the
  golden-image build pipeline per package-manager family (apt / dnf / pacman /
  apk / zypper / xbps), so a runtime install matches the prebuilt variants
  (XFCE, MATE, LXQt, KDE Plasma, Cinnamon, LXDE, IceWM, i3, Openbox,
  Hyprland). Switching only rewrites the config — the next desktop start
  regenerates the launch script for the new DE; your files stay untouched.
- **OpenSSH Server in Install software** — the catalogue gains an OpenSSH
  Server tile. Installing it configures sshd deterministically (port **8022**,
  password authentication, PAM off — reliable inside proot), generates host
  keys, validates the config and starts the daemon right away. It is also
  registered as a **guest service**: an idempotent starter
  (`/usr/local/bin/openvm-services` + `/etc/openvm/services`) is deployed and
  hooked into login shells and the desktop launch script, so sshd comes back
  with every session while OpenVM stays alive. The software sheet shows a
  service card with the port and a ready-to-copy `ssh user@<ip> -p 8022`
  command; removal stops the daemon and retires the service marker.
- **Distribution list trimmed** — Linux Mint, Tails and BlankOn (no official
  arm64 builds) are dropped from the picker entirely: the flat Distribution
  list now carries only distros with a published golden image and no SOON
  preview cards remain.

## [1.11.0] — 2027-01-02

### Features

- **Flat Distribution list in the New environment wizard** — the curated
  top-6 picker and the "MORE" section header are gone: every published distro
  (36+ cards, Alpine + Debian first) sits directly in the DISTRIBUTION list,
  with its Minimal download size. Announced distros without an arm64 image
  yet (Linux Mint, Tails, BlankOn) preview as grayed SOON cards in the same
  list.
- **New distro: Omarchy** — Arch + Hyprland, built from the official Arch
  aarch64 base with a `hyprland` desktop image variant (the image pipeline
  gains the `hyprland` desktop option; launch needs the experimental Wayland
  mode). `opensuse` and the whole long tail now show in the picker too.
- **Kebab → Accounts works** — the Accounts menu item sets the state but the
  AccountManagementSheet was never composed, so nothing opened. It is now
  rendered from MainScreen like the other per-environment overlays.
- **Taskbar comfort pass (XFCE)** — on first desktop launch the panel is
  resized to 44 px and moved to the bottom of the screen (one-shot, live via
  xfconf), so the taskbar is no longer tiny and cramped against the top edge.
- **Developer tools in Install software** — the software catalogue gains
  Node.js, npm, Python 3, pip, Git, build tools (gcc/make), GitHub CLI, htop,
  tmux, jq, curl and wget with per-package-manager names (apt/dnf/pacman/apk/
  zypper/xbps), plus **OpenCode AI CLI** which installs through
  `npm install -g opencode-ai` after the package batch.

## [1.10.0] — 2027-01-02

### Features

- **Settings grouped into category pages** — the Settings tab is now a menu of
  six categories (Appearance · Display & desktop · Keyboard & input · Data &
  permissions · Security · Help & about). Tapping a category opens its own
  full-screen page with a back arrow and a slide transition (system back pops
  one level); the deeper sections (Output, Keyboard, Pointer, Big Screen,
  Experimental, Post-Quantum) keep their dedicated pages underneath. The old
  single long scroll (`SettingsScrollContent`) is gone.
- **Export in the card kebab, Import under Add environment** — the card ⋮ menu
  gains **Export to file (.ovbk)** (the button leaves the container settings
  sheet and global Settings). Tapping "Add environment" (tile, empty state,
  onboarding CTA) opens a chooser: **Create new** (catalog wizard) or
  **Import** (restore an `.ovbk` export through the Android file picker). The
  export / import progress strip moved to the Home screen. The Diagnostics
  overlay is now actually rendered from the card menu.
- **Shortcut bar rows setting** — Settings → Keyboard & input → Keyboard →
  *Shortcut bar rows* renders the virtual shortcut keys in **one scrollable
  row** (default) or **two stacked rows** (Esc, Tab and the arrows stay visible
  without scrolling) in the GUI key bar and the Wayland key popup; the display
  clearance follows the chosen height.
- **Minimal image size on the distro cards** — the New environment distro
  cards show the real download size of the smallest terminal-only image per
  distro ("Lightweight · Minimal 4 MB") from the catalog manifest.
- **More desktop types on existing distros** — the app launches and labels
  **Cinnamon, LXDE, IceWM, i3 and Openbox** images (session commands, readiness
  detection, picker cards with brand icons, catalog normalisation). New
  **"Build desktop variants"** workflow fans the image pipeline over several
  desktops per dispatch; `build-images.yml` is now also a reusable workflow
  (`workflow_call`).

### CI/CD

- `build-desktop-variants.yml`: one dispatch builds MATE / LXQt / KDE / Cinnamon /
  LXDE / IceWM (or any subset) for desktop-capable distros by calling the
  reusable `build-images.yml` once per desktop (max-parallel 2, manifest pushes
  retry on races).

## [1.9.0] — 2027-01-02

### Features

- **Kebab menu on every environment card** — "Launch desktop" stays the single
  full-width primary action; "Open terminal" moved into a three-dot overflow
  menu in the card header (next to Stop). The kebab also exposes **Install
  software**, **Remove software**, Accounts, Diagnostics, Clone, Settings and
  Delete — no more hunting through different screens for per-container actions.
- **Install / Remove software sheets** — a new per-container sheet (from the
  kebab) with a curated app catalog (Chromium, Firefox, VLC, MPV, VS Code,
  Geany, file managers, editors, GIMP, Inkscape) whose package names are
  resolved per distro family (apt / dnf / pacman / apk / zypper / xbps) via
  PackageManagerRegistry, plus a free-text field for arbitrary package names.
  One batched guest invocation per operation with a live streaming log,
  exit-code result row, and the container's installed-software list kept in
  sync on success. Removal keeps personal files in /home. Unsupported distros
  open the sheet with a clear explanation instead of a dead menu entry.

### Bug fixes

- **`sudo` broken with "su: System error"** (Debian family, sudoer mode) —
  util-linux su authenticates via PAM; the stock password stack calls the
  setuid unix_chkpwd helper, which cannot elevate under Android
  NO_NEW_PRIVS/PRoot, so EVERY password failed with "System error". OpenVM now
  installs a permissive /etc/pam.d/su (pam_rootok + pam_permit, distro
  original preserved once as su.openvm-orig) at session start —
  self-healing every existing container — and restores the original in
  restricted mode. `sudo apt-get update` now works.
- **Desktop taskbar cut off behind the Android status bar** — the X11 display
  view (LorieView) rendered edge-to-edge with no inset handling, so with
  system bars visible the XFCE top panel was clipped. The display now applies
  status-bar and navigation-bar inset padding (zero while immersive, so the
  default full-bleed look is unchanged) and the key-bar clearance was
  consolidated behind one shared constant (no double padding).

### Tests

- Suite grew to 1514 unit tests (+39): sudo-shim PAM install/restore
  lifecycle, per-PM software package-name mapping and command construction
  (incl. shell-quoting injection cases), software-sheet state, and the GUI
  display padding decision.

## [1.8.0] — 2027-01-01

### Features

- **Interrupted-install recovery, hardened** — the installer now survives every
  common interruption with zero lost progress: process death mid-download resumes
  the kept `.tmp` via HTTP Range (and the checkpoint restarts the extract stage
  cleanly instead of trusting a half-extracted rootfs), a stale overlong `.tmp`
  that used to deadlock retries with HTTP 416 is now discarded and restarted,
  orphaned parallel-chunk `.mtmp` files are cleaned up on the next attempt, and
  free-space preflights run before download AND extract (crediting bytes already
  on disk) with a friendly "need ~N MB, have M MB" message. The card status shows
  "Resuming interrupted install…" instead of a bare "Resume" marker.
- **Autofix diagnostics, expanded** — Diagnostics now also checks the guest rootfs
  layout (core dirs + usr-merge symlinks), the package database state (dpkg
  status / pacman local), and write permissions on critical rootfs paths, plus an
  absolute 256 MB disk-space floor that runs even outside a container. Every FAIL
  names the repair step or the manual fix; the one-tap Repair remains idempotent.
- **PRoot launch preflight** — before any guest exec the launcher validates the
  rootfs (present, non-empty, has `/bin/sh`, has `/usr/bin/env`) and fails with a
  readable instruction pointing at Diagnostics → Repair instead of a raw
  "'/bin/sh' not found (root = …, $PATH=(null))" fatal. Guest environments are
  built through a single choke point that always exports a valid PATH and never
  forwards Android host-only variables.

- **Phosphor design system — full UI/UX identity overhaul** — the app sheds the
  indigo-violet "Aurora" look for a distinct **phosphor-mint-on-carbon** identity
  (electric mint `#00E5A0`, green-tinted carbon surfaces, coral/amber accents) with a
  **rounded-corner shape language** — soft radii from a single Material 3 shape ramp —
  across every surface: cards, buttons, chips, dialogs, progress bars and sheets.
  Typography moves to **Chakra Petch** (squared display) + **JetBrains Mono**
  (instrument labels, stats readouts, status badges — both SIL OFL, bundled with
  licenses). Nothing about the interaction logic changed — same flows, callbacks and
  semantics, entirely new chassis.
- **Mission Control home** — Home now opens with an instrument-panel header (brand
  tick, Chakra Petch title, mono `NN ENV` readout, hairline with mint leader) and a
  terminal-boot styled empty state (`01/02/03` mono steps with `>` prompt arrows).
- **Console-row container cards** — environments render as console rows: distro brand
  edge strip down the left side, rounded distro tile, status LED next to the mono
  subtitle, mono storage/`INSTALLING` readouts, fully rounded progress bars and action
  buttons.
- **Command Deck navigation** — the floating pill bottom bar is replaced by an
  edge-to-edge carbon deck with a hairline top edge, rounded segment plates and
  mono uppercase labels (HOME / SETTINGS), animating mint fill on selection.
- **Gallery-style install wizard** — the New environment wizard gets rounded distro /
  DE / variant tiles, a segmented step indicator, mono section headers
  (DISTRIBUTION / VARIANT / ACCOUNT / …), mono size readouts, rounded corner
  badges and CTA plates.
- **Terminal chrome** — session tabs are now mono with rounded plates and an active
  session status square; the default terminal palette is **Phosphor Night**
  (mint cursor and ANSI green/cyan on green-tinted carbon).
- **New brand mark** — the launcher (adaptive + monochrome + splash) and in-app logo
  are a rounded OV monogram on mint; splash and window backgrounds are
  green-tinted carbon; all XML themes migrated to the new palette.

- **4-step install wizard (New environment)** — the prebuilt install flow is now a
  proper step wizard: **1. distribution → 2. variant** (Minimal / XFCE / … with real
  download sizes from the catalog) **→ 3. account** (session identity, Linux username,
  optional password with confirmation — password fields hidden in root identity mode
  where no account is provisioned) **→ 4. review** (distro, variant, download + disk
  estimate, account summary) before the Download & install button. Each step gates the
  Next button (catalog ready → published variant → valid credentials).
- **Top 6 distros in the install picker** — the default (catalog/prebuilt) picker now
  offers the six flagship distros only: Alpine, Debian, Ubuntu, Fedora, Arch Linux,
  Kali Linux. The full 40-distro catalog stays published (and reachable via legacy
  package install in debug builds); the install UI is curated.
- **Bootstrap setup prompts are visible again** — the first-run setup wizard
  (installation mode / distro / desktop / **user account** / …) renders its prompts
  into a container that the Setup screen never hosted, making every question —
  including the username/password input — invisible. The Setup screen now hosts the
  prompt area above the install log, with IME padding so text fields stay above the
  soft keyboard.
- **New visual identity** — refreshed branding, theming and accent colors across the
  home screen, cards and settings.
- **Session identity modes at creation** — new containers can be created as a regular
  user with `sudo`, as `root`, or as a restricted user; the choice applies to both
  terminal and desktop sessions of that container.
- **Custom username and optional password at install** — the New environment wizard now
  collects a **Linux username** (default `openvm`, live POSIX validation) and an
  optional **password** with confirmation on the dedicated account step. The chosen
  username is created inside the environment by account provisioning (an explicit
  choice wins over any image-baked account — image adoption is skipped for it), and
  the password is applied to both the user and the mirrored `root` credential (used by
  `sudo`/`su`), then wiped from device storage. Leaving the password empty keeps the
  previous passwordless behavior.
- **Clone environment** — duplicate an installed container (filesystem and settings)
  straight from its card to experiment safely or stage a second environment.
- **Import / export environment via the Android file picker** — backups are portable
  `.ovbk` archives (optionally password-protected with AES-256-GCM) picked through the
  system file picker (SAF); importing always creates a new container and never wipes
  existing ones.
- **Terminal sessions survive swipe-away** — the new "Keep sessions running in
  background" toggle (default on) leaves PTYs alive when the app is swiped away from
  Recents, so long-running jobs keep going; the persistent session notification now
  reflects reality ("Debian · terminal only" / "… · desktop only") and keeps its
  Terminate action.
- **Post-quantum cryptography (NIST FIPS 203 / 204 / 205)** — OpenVM now guards its
  longest-lived secrets — guest account passwords and environment backups — with the
  post-quantum standards NIST finalized in August 2024, closing the
  harvest-now-decrypt-later window on data that must stay secret for years:
  - **FIPS 203 ML-KEM-768** (Kyber) key encapsulation: combined with HKDF-SHA256 and
    AES-256-GCM into a KEM-DEM hybrid, it seals the wizard-chosen guest account
    password at rest (bound to its container id via AES-GCM AAD) instead of leaving
    it in plaintext preferences;
  - **FIPS 204 ML-DSA-65** (Dilithium) digital signatures: password-protected
    environment backups are signed by the device keyring and carry an authenticity
    footer with the signer's public key;
  - **FIPS 205 SLH-DSA-128s** (SPHINCS+) hash-based signatures: the per-device
    keyring self-certifies itself, so tampering with stored key files is detected;
  - **v3 backup format (`PLBK3`)** — the v2 chunked AES-256-GCM stream plus an
    ML-DSA-65 footer; v1/v2 backups still restore unchanged, and a footer that fails
    verification refuses the restore (`PQTamperedBackupException`);
  - implemented through Bouncy Castle's lightweight API (`bcprov-jdk18on` pinned to
    an exact version, 1.86) with direct class references only — no JCE provider
    registration, so it coexists with Android's platform "BC" provider;
  - legacy plaintext preference values still load (upgraded to sealed form on the
    next write), and devices where PQ crypto is unavailable degrade gracefully to
    the previous behavior instead of failing installs;
  - **Settings → Post-Quantum Security** shows per-algorithm status and runs a
    runtime self-test (known-answer-style roundtrips for all three standards);
  - covered by new unit tests (PQCryptoTest, PQKeyringTest, BackupCryptoPqFooterTest)
    plus instrumented coverage of the PQ backup path.

### Bug fixes

- **Session status badge/Stop button** — the controller now exposes the active
  session state through synchronized, id-scoped accessors: only the container
  that actually runs shows "Terminal/Desktop running" and the Stop action,
  terminate/abort always clear the state, and a null container id can never
  keep stale session flags (regression tests cover rapid successive launches).
- **Rounded-corner consistency pass** — every surface now sits on the rounded
  Material 3 shape ramp (dialogs 24dp, buttons/tiles 14dp, chips 6-10dp); the
  status LED and terminal active markers are circles, storage readouts show a
  shimmer skeleton while measuring, cards animate size/state changes, and the
  off-palette blue in the desktop coach plus white-on-mint ink were replaced by
  theme colors (`onAccentInk`).

- **Install-time credentials actually reach the guest** (audit fixes):
  - catalog installs no longer let the image's embedded `.openvm_config.json`
    clobber the wizard's identity choices — username, default user, session identity
    and shell flags set seconds earlier in the wizard now win over image-baked values
    (backup restores keep adopting the image config, as before);
  - a password set at install time is now applied even when the image already carries
    provisioning state (golden images, clones, restored backups) — the marker fast
    path applies it to the user and the mirrored root credential and then deletes it,
    instead of silently dropping it;
  - a soft-failed password step (image without `chpasswd`/`cryptpw`/shadow tooling)
    keeps the pending password for retry on the next session start instead of
    deleting it; unusable pending passwords are dropped;
  - GUI launches no longer replace the password-validating sudo shim v2 with the
    legacy passwordless one — the freshness check now recognizes both shim
    generations via the `OpenVM:` marker, and a fresh install from the launch script
    installs v2 (which supports non-root sudoer sessions instead of erroring out);
  - cloning an environment no longer copies a pending plaintext password pref into
    the clone (where it would never be consumed); the 3-strike unsupported-image path
    deletes it as well.
- **No UI under the system bars anymore** — with edge-to-edge enforced (targetSdk 35+)
  several screens and overlays could end up behind the status bar (top) or the Android
  navigation bar (bottom):
  - the floating bottom bar on Home/Settings now applies `navigationBarsPadding()`;
  - full-screen overlays and dialogs (New environment wizard, Onboarding, Global / Big
    screen / Experimental / Diagnostics settings) gained status- and navigation-bar
    padding, plus IME padding where text fields live;
  - modal sheets (Container settings, Feedback, Account management) with zeroed
    `contentWindowInsets` pad their content above the navigation bar;
  - the Diagnostics screen body (copy/export/repair buttons) pads above the navigation
    bar;
  - the terminal expanded extra-keys panel lifts above the navigation bar (it used to
    touch the window bottom when the IME was replaced);
  - the X11 preferences screen (`:display`) pads its preference list out of the system
    navigation bar and display cutout (edge-to-edge, Android 15+);
  - the GUI special-keys bar (X11) lifts above the navigation bar when bars are visible;
  - the X11 display activity (`:display`) now pads its whole layout root out of the
    system bars whenever the bars are shown (fullscreen preference off) — the desktop,
    extra-keys bar and stub no longer draw underneath them; deprecated translucent
    system-bar flags were removed;
  - the Wayland edge pill clamps its position to the safe area between the status and
    navigation bars (dragging can no longer drop it under a bar); the X11 session pill
    in the app process clamps between the system bars as well.
  Immersive fullscreen (the default for GUI sessions) is unchanged — bars hidden,
  whole screen used.

### Privacy & permissions

- **Permissions center in Settings** — one place for the keep-alive toggle, the
  battery-optimization (Doze) exemption and the notification permission.
- **Storage permissions removed** — `MANAGE_EXTERNAL_STORAGE`, legacy
  `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` and the `requestLegacyExternalStorage`
  flag are gone; backup/restore now go through the Android file picker. The also-unused
  `RECEIVE_BOOT_COMPLETED` permission was dropped. The manifest now declares only what
  the app really uses, each with a comment explaining why.
- **Google Play Protect documentation** — the README gained a permissions table and a
  Play Protect warning section explaining why a sideloaded self-signed APK triggers a
  reputation-based warning (not a malware finding), how to install anyway, how to
  verify the SHA-256 checksum and the long-term developer-verification fix.

### Releases

- **Fixed "invalid APK" on upgrade** — rolling builds previously carried
  `1.0.<commit count>` (e.g. `1.0.354`, versionCode 354) while official tag
  releases froze their versionCode at the tag (v1.5.0 = 292), so the official
  v1.5.0 APK could not be installed over a rolling build: Android refuses with
  `INSTALL_FAILED_VERSION_DOWNGRADE` ("app not installed as package appears to be
  invalid" / "A newer version of this app is already installed"). Rolling builds
  are now versioned **`<latest v* tag>.<commits ahead of that tag>`** (v1.5.0 + 63
  commits → `1.5.0.63`), so a rolling APK never sorts below the newest official
  release — in CI (`android-release.yml`) and in the local-build fallback of
  `app/build.gradle.kts` alike. A fail-fast guard also refuses to publish a tag
  release whose versionCode is below the already-published rolling release, with
  instructions to re-cut the tag instead of shipping an uninstallable upgrade.
- Release APKs now take their **version name from `v*` tags**: tagging `v1.1.0` produces
  APKs named and versioned `1.1.0` (via the new `OPENVM_VERSION_NAME` build override).
  `versionCode` stays the commit count in all cases.
- Releases are now **gated on the unit-test suite** — `:app:testDebugUnitTest` runs in
  `android-release` before `assembleRelease`, so a red test fails the release before
  the expensive R8 build starts.
- Release APK assets follow the exact **`repository-name_version_abi.apk`** naming —
  `OpenVM_<version>_arm64-v8a.apk` and `OpenVM_<version>_universal.apk` (previously
  `OpenVM-<version>-<abi>-release.apk`). Every staged APK is now verified with
  `apksigner` (v2/v3 signature check) inside the release job before anything is
  published; forks without signing secrets keep a `-debugsigned` marker after the ABI.

### CI/CD

- **Android CI** hardening: `paths-ignore` on pushes for docs/license/turnip/manifest
  churn (same list as the release workflow), per-job timeouts (20 min test and build,
  10 min auto-fix), and a ktlint auto-fix job that now also formats `a11y-fix-plugin`,
  stages only the formatted directories, fails on unfixable violations instead of
  silently swallowing them, and retries pushes with a fetch + rebase (up to 3 attempts).
- Toolchain refreshed via the dependabot groups: **AGP 9.5.3, Kotlin 2.5.0,
  Gradle 9.9.4, compose-bom 2026.12.00, Robolectric 4.18.1** — unblocked by moving
  `compileSdk` to `android-37.2` (compose 1.13.1 and androidx.core 1.19.0 AAR metadata
  demand API 37.1+; `targetSdk` deliberately stays 36), plus GitHub Actions bumps
  (checkout@v7, setup-java@v6, setup-gradle@v6, artifact@v7/@v8).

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
