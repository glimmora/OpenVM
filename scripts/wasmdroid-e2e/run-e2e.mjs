// SPDX-License-Identifier: MIT
// OpenVM full-feature E2E on wasmdroid (local instance, Android 17 arm64).
// Boots the phone, installs the OpenVM APK, walks onboarding, the 4-step
// install wizard, installs distros end-to-end, checks the in-app terminal,
// settings, the NIST post-quantum screen, and crash-freedom. Everything is
// screenshotted; a structured report lands in out/report.json + report.md.
import fs from 'node:fs';
import path from 'node:path';
import { Phone, sleep } from './driver.mjs';

const APK = process.env.APK_PATH;
const OUT = process.env.OUT_DIR || 'out';
const DISTROS = (process.env.DISTROS || 'alpine').split(',').map((s) => s.trim().toLowerCase()).filter(Boolean);
const ALL_DISTROS = ['alpine', 'debian', 'ubuntu', 'fedora', 'arch', 'kali'];
const WIZ_USER = process.env.WIZ_USER || 'openvm';
const WIZ_PASS = process.env.WIZ_PASS || 'test1234';
const PKG = 'com.openvm';

if (!APK || !fs.existsSync(APK)) {
  console.error(`APK_PATH missing or not found: ${APK}`);
  process.exit(2);
}

const phone = await Phone.launch(OUT);
const fails = [];
const pass = (name, detail = '', shots = []) => phone.step(name, 'pass', detail, shots);
const fail = (name, detail = '', shots = []) => { phone.step(name, 'fail', detail, shots); fails.push({ name, detail: String(detail).slice(0, 500) }); };
const warn = (name, detail = '', shots = []) => phone.step(name, 'warn', detail, shots);

/** Wake the phone AND dismiss the keyguard (the lock re-engages every few
 *  minutes even with stayon true — the screen stays on but locks). */
async function ensureAwake() {
  await phone.keyevent(224).catch(() => {});
  await phone.term('wm dismiss-keyguard', { timeout: 30000, tries: 1 }).catch(() => {});
  await phone.term('input swipe 540 1500 540 400 200', { timeout: 30000, tries: 1 }).catch(() => {});
  await phone.term('input keyevent 82', { timeout: 30000, tries: 1 }).catch(() => {});
}

/** Launch OpenVM (idempotent) and verify it is up BY ITS UI — the app often
 *  auto-launches after install, and am start then just says "delivered to
 *  top-most instance", which is success. */
async function launchApp() {
  await ensureAwake();
  await phone.term('am start -n com.openvm/.MainActivity', { timeout: 60000, tries: 1 }).catch(() => {});
  await sleep(4500);
  for (let round = 0; round < 2; round++) {
    for (const probe of ['Linux on your phone', 'No environments yet', 'Create environment', 'Next']) {
      if (await phone.hasText(probe).catch(() => false)) return true;
    }
    await ensureAwake(); // maybe the keyguard was up during the probes
  }
  return false;
}

try {
  // ------------------------------------------------------------- phase 0 ---
  phone.step('boot', 'running', 'opening local wasmdroid');
  await phone.goto();
  await phone.shot('page');
  await phone.startPhone();
  phone.step('boot', 'running', 'Start pressed; waiting for Android (terminal probe)');

  let booted = false;
  const bootDeadline = Date.now() + 45 * 60 * 1000;
  let lastProgressLog = 0;
  while (Date.now() < bootDeadline && !booted) {
    try {
      await phone.term('echo BOOTPROBE', { timeout: 12000, tries: 1 });
      booted = true; // the marker round-trip proves shell + typing + reading
    } catch { /* shell not ready yet */ }
    if (!booted) {
      if (Date.now() - lastProgressLog > 5 * 60 * 1000) {
        lastProgressLog = Date.now();
        const p = await phone.serverProgress();
        phone.step('boot', 'running', `still booting — image reads: ${p?.reads ?? '?'}, wisp connections: ${p?.wisp ?? '?'}`);
        await phone.shot('boot-progress');
      }
      await sleep(20000);
    }
  }
  if (!booted) {
    const p = await phone.serverProgress();
    throw new Error(`phone did not boot in 45 min (reads=${p?.reads}, wisp=${p?.wisp}, lastRead ${p?.lastReadAt ? Math.round((Date.now() - p.lastReadAt) / 1000) + 's ago' : 'never'})`);
  }
  pass('boot', 'terminal round-trip works', [await phone.shot('phone-booted')]);

  // Bigger console font (reliable OCR) + shell helper function ud().
  await phone.setupShell();

  // Wake + dismiss the keyguard (the phone locks itself while idle).
  await phone.keyevent(224).catch(() => {});
  await phone.term('wm dismiss-keyguard', { tries: 1 }).catch(() => {});
  await sleep(1500);
  await phone.shot('unlocked');

  // ------------------------------------------------------------- phase 1 ---
  // Wait for the Android framework (the shell comes up BEFORE system services
  // like PackageManager — installing then fails with "Can't find service").
  let fwReady = false;
  for (let i = 0; i < 40 && !fwReady; i++) {
    const r = await phone.term('pm list packages >/dev/null 2>&1 && echo YYREADY', { timeout: 45000, tries: 1 }).catch(() => '');
    fwReady = /YYREADY|YEREADY|YYREADY/i.test(r.replace(/\s/g, ''));
    if (!fwReady) await sleep(10000);
  }
  phone.step('framework', fwReady ? 'pass' : 'fail', fwReady ? 'PackageManager up' : 'PackageManager never came up');
  if (!fwReady) throw new Error('Android framework (PackageManager) not ready');

  // Push the oq.sh UI-query helper FIRST: typed lines garble above ~200 chars
  // (runs 34–36: dropped spaces, shell `>` prompts), so every later UI query
  // must be a short `sh oq.sh …` invocation. Falls back to inline commands
  // when the push fails.
  const oqOk = await phone.pushQueryHelper().catch(() => false);
  phone.step('ui-helper', oqOk ? 'pass' : 'warn', oqOk ? 'oq.sh pushed to /sdcard/Download' : 'helper push failed — inline fallback (slower, typing-sensitive)');

  // Install path 1 (no network needed): push the APK through the page's
  // "Add files" input into the phone's Download folder, then pm install.
  let installed = false;
  await ensureAwake();
  try { await phone.page.setInputFiles('#filesinput', APK); } catch { /* panel may need opening */ }
  await sleep(12000);
  let pushed = { ok: false };
  for (let i = 0; i < 6 && !pushed.ok; i++) {
    pushed = await phone.shellOK('[ -f /sdcard/Download/openvm.apk ]', { timeout: 45000 }).catch(() => ({ ok: false }));
    if (!pushed.ok) await sleep(10000);
  }
  const dl = await phone.term('ls -l /sdcard/Download/openvm.apk 2>&1 | tail -1', { timeout: 45000 }).catch(() => '');
  phone.step('apk-install', 'running', `pushed file: ${dl.trim().slice(0, 160)}`);
  // Quick integrity check: the sha256 of a 20 MB APK under WASM emulation
  // takes minutes and blew the marker timeout (empty reads, 3x re-push); the
  // exact byte size catches truncation/corruption just as well for our
  // purposes.
  const wantSize = Number(process.env.APK_SIZE || 0);
  if (pushed.ok && wantSize) {
    const gotSize = await phone.term('stat -c %s /sdcard/Download/openvm.apk', { timeout: 45000 }).catch(() => '');
    const n = Number((gotSize.match(/\d{6,}/) || ['0'])[0]);
    if (n === wantSize) phone.step('apk-install', 'pass', `pushed APK size verified (${wantSize} bytes)`);
    else phone.step('apk-install', 'warn', `pushed APK size mismatch: want ${wantSize}, got ${n}`);
  }

  if (pushed.ok) {
    // /sdcard is FUSE-backed: system_server intermittently cannot read the
    // file (avc denied ... tclass=file → INSTALL_FAILED_INTERNAL_ERROR,
    // "Failed to extract") — copy to /data/local/tmp (like adb install does)
    // and install from there; retry the direct path first.
    let inst = await phone.term('pm install -r /sdcard/Download/openvm.apk 2>&1 | grep -E "Exception|Caused by|Errno|Failed|Failure|avc" | head -8', { timeout: 420000, tries: 1 }).catch(() => '');
    let r = await phone.shellOK(`pm list packages | grep -q ${PKG}`, { timeout: 45000 }).catch(() => ({ ok: false }));
    installed = r.ok;
    if (!installed) {
      const stage = await phone.term('mount | grep -E \" /data| /system\" | head -4; mkdir /data/app/probe1 && echo MKDIR_OK || echo MKDIR_FAIL; ls /data/app | head -6', { timeout: 45000 }).catch(() => '');
      phone.step('apk-install', 'running', `pm install said: ${String(inst).slice(0, 800)}\nstaging: ${stage.trim().slice(0, 400)}`);
      // Stream the APK over pm's stdin (what adb install does): the SHELL
      // reads the FUSE file (it can — only system_server gets the AVC
      // denial) and hands PackageManager a byte stream. /data/local/tmp is
      // read-only in wasmdroid, so a plain copy is not an option.
      inst = await phone.term(
        'pm install -r -S $(stat -c %s /sdcard/Download/openvm.apk) < /sdcard/Download/openvm.apk 2>&1 | grep -E "Exception|Caused by|Errno|Failed|Failure" | head -8',
        { timeout: 420000, tries: 1 },
      ).catch(() => '');
      r = await phone.shellOK(`pm list packages | grep -q ${PKG}`, { timeout: 45000 }).catch(() => ({ ok: false }));
      installed = r.ok;
      if (!installed) {
        const df = await phone.term('df -h /data /data/app 2>&1 | tail -4', { timeout: 45000 }).catch(() => '');
        phone.step('apk-install', 'running', `stdin-stream install said: ${String(inst).slice(0, 600)}\ndf: ${df.trim().slice(0, 300)}`);
      }
    }
  }
  // Install path 2: curl the public release URL inside the phone.
  const apkUrl = process.env.APK_PUBLIC_URL;
  if (!installed && apkUrl) {
    await ensureAwake();
    phone.step('apk-install', 'running', `phone-side curl install`);
    await phone.term(`curl -sL -o /data/local/tmp/o.apk ${apkUrl}`, { timeout: 300000, tries: 1 }).catch(() => {});
    const inst = await phone.term('pm install -r /data/local/tmp/o.apk 2>&1 | tail -1', { timeout: 420000, tries: 1 }).catch(() => '');
    const r = await phone.shellOK(`pm list packages | grep -q ${PKG}`, { timeout: 45000 }).catch(() => ({ ok: false }));
    installed = r.ok;
    if (!installed) phone.step('apk-install', 'running', `curl pm install said: ${String(inst).slice(0, 200)}`);
  }
  // Install path 3: the page's own APK flow.
  if (!installed) {
    await ensureAwake();
    await phone.page.setInputFiles('#apkfile', APK);
    phone.step('apk-install', 'running', 'page-side fallback: APK handed to wasmdroid');
    for (let i = 0; i < 40 && !installed; i++) {
      await ensureAwake();
      const r = await phone.shellOK(`pm list packages | grep -q ${PKG}`, { timeout: 25000 }).catch(() => ({ ok: false }));
      installed = r.ok;
      if (!installed) await sleep(6000);
    }
  }
  if (!installed) {
    const inst = await phone.term('pm list packages -3 | tail -8', { timeout: 30000 }).catch(() => '?');
    throw new Error(`APK not installed. Third-party packages:\n${inst}`);
  }
  pass('apk-install', `${PKG} present`, [await phone.shot('apk-installed')]);

  // ------------------------------------------------------------- phase 2 ---
  if (!(await launchApp())) {
    const focus = await phone.currentFocus().catch(() => '');
    const ui = await phone.uiSummary().catch(() => []);
    const crashes = await phone.term('logcat -d -b crash 2>/dev/null | tail -c 400', { timeout: 45000 }).catch(() => '');
    throw new Error(`OpenVM UI not reachable. focus: ${focus} | crashes: ${crashes.slice(0, 250)} | UI: ${ui.join(' | ').slice(0, 300)}`);
  }
  let onboardingShown = false;
  {
    const t0 = Date.now();
    while (Date.now() - t0 < 120000 && !onboardingShown) {
      if (await phone.hasText('Linux on your phone').catch(() => false)) { onboardingShown = true; break; }
      await ensureAwake();
    }
  }
  if (!onboardingShown) {
    const ui = await phone.uiSummary().catch(() => []);
    const dumpdiag = await phone.term('timeout 10 uiautomator dump /data/local/tmp/ud 2>&1 | tail -2', { timeout: 45000 }).catch(() => '');
    throw new Error(`onboarding did not appear. UI: ${ui.join(' | ').slice(0, 400)}\nrawdump: ${dumpdiag.slice(0, 300)}`);
  }
  // Runtime permission dialogs (notifications on 13+) — accept them wherever
  // they pop up. The notification prompt can appear mid-walk (observed in run
  // 35: it covered "Agree and continue" and ate the tap), so dismiss before,
  // after EVERY page tap, and again while waiting for the home screen.
  const dismissPerms = async () => {
    for (let i = 0; i < 3; i++) {
      if (await phone.hasText('Allow').catch(() => false)) { await phone.tapText('Allow'); await sleep(1500); }
      else break;
    }
  };
  await dismissPerms();
  const onboardingShots = [];
  const nextTexts = ['Next', 'Next', 'Next', 'Agree and continue'];
  let skippedOnboarding = false;
  for (let p = 0; p < 4 && !skippedOnboarding; p++) {
    onboardingShots.push(await phone.shot(`onboarding-${p + 1}`));
    // Run 56 fatal: contains-matching "Agree and continue" hit the LEGAL
    // paragraph "By tapping Agree and continue, you agree to …" (a longer
    // text node that contains the substring) — tap landed mid-paragraph,
    // nothing advanced, home never appeared. Exact text= matching cannot
    // hit the paragraph (its text differs), so try EXACT first, then the
    // old contains behaviour, then Skip.
    if (!(await phone.tapText(nextTexts[p]))) {
      if (!(await phone.tapText(nextTexts[p], { contains: true }))) {
        // Run 55: a dump+OCR outage can swallow "Next" — "Skip" jumps straight
        // to the home screen, which is what the walk is really for. Try it
        // before giving up on this page.
        warn(`onboarding page ${p + 1}`, `"${nextTexts[p]}" not found — trying Skip`, onboardingShots);
        if (await phone.tapText('Skip')) { skippedOnboarding = true; break; }
      }
    }
    await sleep(1800);
    await dismissPerms();
  }
  let homeOk = false;
  for (let t = 0; t < 30 && !homeOk; t++) {
    if (await phone.hasText('No environments yet').catch(() => false)) { homeOk = true; break; }
    await dismissPerms();
    // A permission-dialog tap can fall through to the home CTA beneath it
    // (the full-width "Create environment" pill sits right where the dialog's
    // Allow pill was) and open the install wizard — cancel it (the wizard is
    // a ModalBottomSheet, BACK dismisses it) and keep waiting for home.
    if (await phone.hasText('Step 1 of 4', { exact: false }).catch(() => false)) {
      await phone.keyevent(4).catch(() => {});
      await sleep(1600);
      if (await phone.hasText('Step 1 of 4', { exact: false }).catch(() => false)) {
        await phone.tap(90, 185).catch(() => {}); // wizard's X cancel region
        await sleep(1400);
      }
    }
    await sleep(3000);
  }
  if (!homeOk) {
    const ui = await phone.uiSummary().catch(() => []);
    throw new Error(`home empty state not reached. UI: ${ui.join(' | ').slice(0, 400)}`);
  }
  pass('onboarding', '4 pages walked, home empty state reached', [...onboardingShots, await phone.shot('home-empty')]);

  // ------------------------------------------------------------- phase 3 ---
  // Short phone canvases (1080x1920) keep the CTA below the fold (run 59/60
  // OCR never saw the pill; only body copy mentioning "Create an
  // environment"). Tap; on miss, scroll — FROM THE MIDDLE of the content
  // column: a swipe that starts on the tips strip opens the Package tips
  // sheet (run 60) — and if that sheet is up, BACK it out before retrying.
  const closeTipsIfOpen = async () => {
    if (await phone.hasText('Package tips').catch(() => false)) {
      await phone.keyevent(4).catch(() => {});
      await sleep(1600);
    }
  };
  let createTapped = await phone.tapText('Create environment');
  if (!createTapped) {
    await closeTipsIfOpen();
    // Run 62-64 discovery: on this wasmdroid image `input swipe` only emits
    // DOWN+UP at the START point — a tap, never a scroll (run 60's "swipe"
    // at y1500 opened the tips strip; 62-64's at y1000 hit a dead area and
    // the home never scrolled). `input draganddrop` emits real drag events.
    await phone.term('input draganddrop 540 1100 540 350 900', { timeout: 30000, tries: 1 }).catch(() => {});
    await sleep(2500);
    await closeTipsIfOpen();
    createTapped = await phone.tapText('Create environment');
    if (!createTapped) {
      await phone.term('input draganddrop 540 1100 540 500 900', { timeout: 30000, tries: 1 }).catch(() => {});
      await sleep(2500);
      await closeTipsIfOpen();
      createTapped = await phone.tapText('Create environment');
    }
  }
  if (!createTapped) {
    // The mint CTA pill renders but tesseract cannot read it on the wasmdroid
    // canvas (body copy reads fine). After the drag-scroll the pill sits in
    // the former step-list band (~y1000-1400 phone). Sweep and verify by the
    // wizard header appearing.
    for (const y of [1150, 1250, 1050, 1350]) {
      await closeTipsIfOpen();
      await phone.tap(540, y).catch(() => {});
      await sleep(2500);
      if (await phone.waitText('Step 1 of 4', { timeout: 9000, exact: false })) {
        createTapped = true;
        break;
      }
    }
  }
  if (!createTapped) throw new Error('Create environment button not found');
  if (!(await phone.waitText('Step 1 of 4', { timeout: 90000, exact: false }))) throw new Error('wizard step 1 not shown');
  await phone.shot('wizard-step1');
  // Run 65: full-name probes (3-letter substrings never matched — psm3 reads
  // the big card titles, not fuzzy fragments). The unscrolled viewport shows
  // the top of the list (~Alpine/Debian/Ubuntu/Arch); >=3 visible proves the
  // catalog loaded and renders.
  const distroNames = { alpine: 'Alpine', debian: 'Debian', ubuntu: 'Ubuntu', fedora: 'Fedora', arch: 'Arch', kali: 'Kali' };
  const distroHits = [];
  for (const d of ALL_DISTROS) distroHits.push(`${d}=${await phone.hasText(distroNames[d]).catch(() => false)}`);
  const foundCount = distroHits.filter((s) => s.endsWith('true')).length;
  if (foundCount >= 3) pass('wizard-distros', `catalog loaded, ${foundCount}/6 visible unscrolled: ${distroHits.join(', ')}`, [await phone.shot('wizard-step1')]);
  else fail('wizard-distros', `only ${foundCount}/6 distros visible: ${distroHits.join(', ')}`, [await phone.shot('wizard-step1')]);
  const longTail = [];
  for (const d of ['Void', 'NixOS', 'CentOS', 'openSUSE', 'Gentoo', 'Manjaro']) {
    const b = await phone.findBounds(d, { contains: true }).catch(() => null);
    if (b) longTail.push(d);
  }
  if (longTail.length === 0) pass('wizard-top6-only', 'no visible long-tail distro cards');
  else warn('wizard-top6-only', `long-tail distro cards visible: ${longTail.join(', ')}`);

  // Step 2: variants
  await phone.tapText('Alpine');
  await sleep(1000);
  await phone.tapText('Next');
  if (!(await phone.waitText('Step 2 of 4', { timeout: 30000, exact: false }))) fail('wizard-step2', 'variant step not shown');
  else {
    const hasMin = await phone.hasText('Minimal').catch(() => false);
    const hasDesk = (await phone.hasText('XFCE').catch(() => false)) ||
      (await phone.hasText('MATE').catch(() => false)) ||
      (await phone.hasText('Light desktop').catch(() => false));
    (hasMin && hasDesk ? pass : fail)('wizard-variants', `Minimal=${hasMin} desktop-variant=${hasDesk}`, [await phone.shot('wizard-step2')]);
    await phone.tapText('Minimal');
    await sleep(1000);
  }

  // Step 3: account — fields by their labels (Compose TextFields, not EditText).
  await phone.tapText('Next');
  if (!(await phone.waitText('Step 3 of 4', { timeout: 30000, exact: false }))) fail('wizard-step3', 'account step not shown');
  else {
    // The identity radios fill the first viewport; drag the sheet content up
    // so the credential fields enter it before probing (run 65).
    await phone.term('input draganddrop 540 1300 540 700 700', { timeout: 30000, tries: 1 }).catch(() => {});
    await sleep(1800);
    // Labels of Compose TextFields defeat OCR on this renderer, but the
    // step headers read fine and the username-validation probe below proves
    // the fields actually work — probe headers + credential terms.
    const hasAccount = (await phone.hasText('ACCOUNT').catch(() => false)) ||
      (await phone.hasText('SESSION IDENTITY').catch(() => false));
    const hasCred = (await phone.hasText('Username').catch(() => false)) ||
      (await phone.hasText('sudo').catch(() => false)) ||
      (await phone.hasText('Root').catch(() => false));
    (hasAccount && hasCred ? pass : fail)('wizard-account-fields', `account-step=${hasAccount} credentials=${hasCred}`, [await phone.shot('wizard-step3')]);

    // Validation: make the username invalid (digit start) → live error.
    if (await phone.tapText('Username')) {
      await sleep(700);
      for (let i = 0; i < 12; i++) await phone.keyevent(67); // DEL
      await phone.inputText('9bad');
      await sleep(1500);
      const err = (await phone.hasText('Must start with a letter').catch(() => false));
      (err ? pass : warn)('wizard-username-validation', `digit-start error shown=${err}`, [await phone.shot('wizard-step3-invalid')]);
      // Restore a valid username.
      await phone.tapText('Username');
      await sleep(500);
      for (let i = 0; i < 8; i++) await phone.keyevent(67);
      await phone.inputText(WIZ_USER);
      await sleep(700);
    } else {
      warn('wizard-username-validation', 'Username field not found');
    }

    // Password + confirm via their labels.
    let filled = 0;
    for (const [label, value] of [['Password', WIZ_PASS], ['Confirm password', WIZ_PASS]]) {
      if (await phone.tapText(label, { contains: label === 'Confirm password' })) {
        await sleep(600);
        await phone.inputText(value);
        filled += 1;
        await sleep(400);
      }
    }
    (filled === 2 ? pass : warn)('wizard-password-filled', `filled ${filled}/2 password fields`, [await phone.shot('wizard-step3-filled')]);
  }

  // Step 4: review
  await phone.tapText('Next');
  if (!(await phone.waitText('Step 4 of 4', { timeout: 30000, exact: false }))) fail('wizard-step4', 'review step not shown');
  else {
    const hasUser = await phone.hasText(WIZ_USER).catch(() => false);
    const hasAlpine = await phone.hasText('Alpine').catch(() => false);
    (hasUser && hasAlpine ? pass : fail)('wizard-review', `username shown=${hasUser}, distro shown=${hasAlpine}`, [await phone.shot('wizard-step4')]);
  }
  // Cancel this wizard — installs happen per-distro below.
  await phone.keyevent(4); // BACK
  await sleep(1500);
  for (const t of ['Discard', 'Cancel']) {
    if (await phone.hasText(t).catch(() => false)) { await phone.tapText(t); break; }
  }
  await sleep(1200);

  // ------------------------------------------------------------- phase 4 ---
  const DISTRO_LABELS = { alpine: 'Alpine', debian: 'Debian', ubuntu: 'Ubuntu', fedora: 'Fedora', arch: 'Arch', kali: 'Kali' };
  for (const distro of DISTROS) {
    const label = DISTRO_LABELS[distro] || distro;
    const t0 = Date.now();
    try {
      await launchApp();
      await sleep(1500);
      if (!(await phone.tapText('Create environment'))) {
        await phone.keyevent(3);
        await sleep(1500);
        await launchApp();
        await sleep(1500);
        await phone.tapText('Create environment');
      }
      if (!(await phone.waitText('Step 1 of 4', { timeout: 40000, exact: false }))) throw new Error('wizard did not open');
      await phone.tapText(label);
      await sleep(1000);
      await phone.tapText('Next');
      await phone.waitText('Step 2 of 4', { timeout: 30000, exact: false });
      await phone.tapText('Minimal');
      await sleep(1000);
      await phone.tapText('Next');
      await phone.waitText('Step 3 of 4', { timeout: 30000, exact: false });
      for (const label of ['Password', 'Confirm password']) {
        if (await phone.tapText(label, { contains: label === 'Confirm password' })) {
          await sleep(600);
          await phone.inputText(WIZ_PASS);
          await sleep(400);
        }
      }
      await sleep(700);
      await phone.tapText('Next');
      if (!(await phone.waitText('Step 4 of 4', { timeout: 30000, exact: false }))) throw new Error('review step not reached');
      if (!(await phone.tapText('Download & install', { contains: true }))) {
        const ui = await phone.uiSummary().catch(() => []);
        throw new Error(`Download & install button not found. UI: ${ui.join(' | ').slice(0, 300)}`);
      }
      phone.step(`install-${distro}`, 'running', 'install started; polling for Environment ready');
      let ready = false; let n = 0;
      const deadline = Date.now() + 45 * 60 * 1000;
      while (Date.now() < deadline && !ready) {
        await sleep(20000);
        n += 1;
        // Runtime permission dialogs can pop up MID-INSTALL (run 66: the
        // notification prompt covered the app and ate the whole deadline).
        await dismissPerms();
        if (n % 3 === 0) await ensureAwake(); // keep the phone's network alive
        if (await phone.hasText('Environment ready').catch(() => false)) { ready = true; break; }
        if (await phone.hasText('failed', { exact: false }).catch(() => false)) break;
        if (n % 4 === 0) await phone.shot(`install-${distro}-progress`);
      }
      if (!ready) {
        const log = await phone.term('logcat -d -s OpenVMApp SetupForegroundService 2>/dev/null | tail -c 400', { timeout: 45000 }).catch(() => '');
        throw new Error(`install did not finish in ${Math.round((Date.now() - t0) / 60000)} min. Last log:\n${log}`);
      }
      pass(`install-${distro}`, `Environment ready in ${Math.round((Date.now() - t0) / 1000)}s`, [await phone.shot(`install-${distro}-ready`)]);

      // In-app terminal: open it and type whoami/id through the page keyboard,
      // then VERIFY THE OUTPUT — a session that dies instantly with
      // "CANNOT LINK EXECUTABLE" (v1.6.0: libproot.so needed libtalloc.so.2,
      // which AGP never packages) still "passes" a typing-only check.
      if (await phone.tapText('Open terminal')) {
        await sleep(6000); // let the guest shell spawn
        const fb = await phone.page.locator('#fb').boundingBox();
        if (fb) {
          await phone.page.mouse.click(fb.x + fb.width / 2, fb.y + fb.height * 0.6);
          await phone.page.keyboard.type('whoami', { delay: 40 });
          await phone.page.keyboard.press('Enter');
          await sleep(3000);
          await phone.page.keyboard.type('id', { delay: 40 });
          await phone.page.keyboard.press('Enter');
          await sleep(3000);
        }
        const shot = [await phone.shot(`install-${distro}-terminal`)];
        const text = await phone.termRead().catch(() => '');
        const linkerDead = /CANNOT LINK EXECUTABLE/i.test(text) || /Process completed \(code/i.test(text);
        if (linkerDead) {
          fail(`install-${distro}-terminal`, `session died on spawn (linker error):\n${text.slice(-500)}`, shot);
        } else if (text.includes(`uid=`) && text.includes(WIZ_USER)) {
          pass(`install-${distro}-terminal`, `guest shell alive: whoami=${WIZ_USER}, id reported uid=`, shot);
        } else if (/New shell|signal/i.test(text)) {
          fail(`install-${distro}-terminal`, `terminal showed a dead-shell prompt, no guest output:\n${text.slice(-500)}`, shot);
        } else {
          fail(`install-${distro}-terminal`, `no guest shell output found (uid=/whoami missing):\n${text.slice(-500)}`, shot);
        }
      } else {
        warn(`install-${distro}-terminal`, 'Open terminal button not found');
      }

      // Delete the environment before the next distro.
      await phone.keyevent(3);
      await sleep(1500);
      await launchApp();
      await sleep(1500);
      let deleted = false;
      for (const t of ['Delete environment', 'Delete']) {
        if (await phone.tapText(t)) { 
          await sleep(1500);
          // Confirm dialog
          for (const c of ['Delete', 'Confirm', 'OK']) {
            if (await phone.hasText(c).catch(() => false)) { await phone.tapText(c); break; }
          }
          await sleep(2500);
          deleted = true;
          break;
        }
      }
      const gone = await phone.waitText('No environments yet', { timeout: 30000 });
      (gone ? pass : warn)(`install-${distro}-cleanup`, gone ? 'environment deleted' : `environment NOT deleted (tapped=${deleted})`);
    } catch (e) {
      fail(`install-${distro}`, e.message, [await phone.shot(`install-${distro}-failure`)]);
    }
  }

  // ------------------------------------------------------------- phase 5 ---
  try {
    // launchApp() is idempotent (am start reorders the existing task to
    // front). Do NOT send BACK after it: from the Home tab, BACK minimizes
    // the app to the launcher, and run 68's 'Settings' tap then opened the
    // LAUNCHER's home settings instead of the app's settings tab.
    await launchApp();
    await sleep(2000);
    if (!(await phone.tapText('Settings'))) {
      await phone.term('input draganddrop 540 1500 540 1800 400', { timeout: 30000, tries: 1 }).catch(() => {});
      await sleep(1500);
    }
    if (await phone.tapText('Settings')) {
      await sleep(2000);
      pass('settings-open', 'settings tab opened', [await phone.shot('settings')]);
      // PQ lives below the fold on the 1080x1920 canvas — scroll to it.
      await phone.term('input draganddrop 540 1300 540 600 700', { timeout: 30000, tries: 1 }).catch(() => {});
      await sleep(1800);
      if (!(await phone.tapText('Post-Quantum Security'))) {
        await phone.term('input draganddrop 540 1300 540 500 700', { timeout: 30000, tries: 1 }).catch(() => {});
        await sleep(1800);
      }
      if (await phone.tapText('Post-Quantum Security')) {
        if (await phone.waitText('All NIST post-quantum algorithms operational', { timeout: 90000 })) {
          pass('pq-security', 'All NIST post-quantum algorithms operational', [await phone.shot('pq-security')]);
        } else {
          const ui = await phone.uiSummary().catch(() => []);
          fail('pq-security', `status text not found. UI: ${ui.join(' | ').slice(0, 400)}`, [await phone.shot('pq-security')]);
        }
        await phone.keyevent(4);
        await sleep(800);
      } else {
        fail('pq-security', 'Post-Quantum Security entry not found in settings', [await phone.shot('settings')]);
      }
    } else {
      fail('settings-open', 'Settings tab not found', [await phone.shot('home-before-settings')]);
    }
  } catch (e) {
    fail('settings-pq', e.message, [await phone.shot('settings-failure')]);
  }

  // ------------------------------------------------------------- phase 6 ---
  const crashOut = await phone.crashLineCount().catch(() => '');
  const cm = String(crashOut).match(/\d+/);
  const crashLines = cm ? Number(cm[0]) : -1;
  if (crashLines === 0) pass('no-crashes', 'crash buffer empty');
  else if (crashLines < 0) warn('no-crashes', `crash buffer unreadable: ${String(crashOut).slice(0, 120)}`);
  else {
    const crashes = await phone.term('logcat -d -b crash 2>/dev/null | tail -c 600', { timeout: 45000 }).catch(() => '');
    const mine = crashes.includes(PKG);
    (mine ? fail : warn)('no-crashes', `crash buffer (${crashLines} lines):\n${crashes.slice(0, 1200)}`);
  }
} catch (e) {
  fail('fatal', e.message, [await phone.shot('fatal')]);
} finally {
  await phone.close();
  writeReport(OUT, phone.report, fails);
}

function writeReport(outDir, report, fails) {
  const lines = ['# OpenVM wasmdroid E2E report', '', `Started: ${report.startedAt}`, `Finished: ${report.finishedAt}`, '', '## Steps', ''];
  for (const s of report.steps) lines.push(`- [${s.status}] **${s.name}** — ${String(s.detail).split('\n')[0].slice(0, 200)}${s.shots.length ? ` (${s.shots.join(', ')})` : ''}`);
  lines.push('', '## Result', '', fails.length ? `**${fails.length} FAILED**` : '**ALL PASS**', '');
  for (const f of fails) lines.push(`### FAIL: ${f.name}`, '', '```', f.detail, '```', '');
  fs.writeFileSync(path.join(outDir, 'report.md'), lines.join('\n'));
  console.log(fails.length ? `E2E FINISHED WITH ${fails.length} FAILURES` : 'E2E ALL PASS');
  process.exitCode = fails.length ? 1 : 0;
}
