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

/** Launch OpenVM and verify it is the focused window (monkey fallback). */
async function launchApp() {
  const start = await phone.term('am start -n com.openvm/.MainActivity 2>&1 | tail -1', { timeout: 45000 }).catch(() => '');
  await sleep(4000);
  let focus = await phone.currentFocus().catch(() => '');
  if (!focus.includes('com.openvm')) {
    await phone.term('monkey -p com.openvm -c android.intent.category.LAUNCHER 1 2>&1 | tail -1', { timeout: 45000 }).catch(() => '');
    await sleep(4000);
    focus = await phone.currentFocus().catch(() => '');
  }
  return { start: start.trim(), focus: focus.trim() };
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
  // Install INSIDE the phone: curl the public release URL through the phone's
  // own network, then pm install (deterministic, lock-screen independent).
  const apkUrl = process.env.APK_PUBLIC_URL;
  let installed = false;
  if (apkUrl) {
    phone.step('apk-install', 'running', `phone-side install: ${apkUrl}`);
    const dl = await phone.term(`curl -sL -o /data/local/tmp/o.apk ${apkUrl}`, { timeout: 300000, tries: 1 }).catch(() => '');
    const sz = await phone.term('wc -c < /data/local/tmp/o.apk 2>/dev/null', { timeout: 45000 }).catch(() => '');
    if (/\d{6,}/.test(sz)) { // >99KB → downloaded
      const inst = await phone.term('pm install -r /data/local/tmp/o.apk 2>&1 | tail -1', { timeout: 240000 }).catch(() => '');
      const r = await phone.shellOK(`pm list packages | grep -q ${PKG}`, { timeout: 45000 }).catch(() => ({ ok: false }));
      installed = r.ok;
      if (!installed) phone.step('apk-install', 'running', `pm install said: ${String(inst).slice(0, 200)}`);
    } else {
      phone.step('apk-install', 'running', `download size OCR: ${sz}`);
    }
  }
  if (!installed) {
    // Fallback: the page's own APK flow.
    await phone.page.setInputFiles('#apkfile', APK);
    phone.step('apk-install', 'running', 'page-side fallback: APK handed to wasmdroid');
    for (let i = 0; i < 50 && !installed; i++) {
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
  const launch1 = await launchApp();
  if (!launch1.focus.includes('com.openvm')) {
    const crashes = await phone.term('logcat -d -b crash 2>/dev/null | tail -c 500', { timeout: 45000 }).catch(() => '');
    const ui = await phone.uiSummary().catch(() => []);
    throw new Error(`OpenVM did not come to the foreground. am start: ${launch1.start} | focus: ${launch1.focus} | crashes: ${crashes.slice(0, 300)} | UI: ${ui.join(' | ').slice(0, 300)}`);
  }
  if (!(await phone.waitText('Linux on your phone', { timeout: 90000 }))) {
    const ui = await phone.uiSummary().catch(() => []);
    throw new Error(`onboarding did not appear (focus=${launch1.focus}). UI: ${ui.join(' | ').slice(0, 400)}`);
  }
  // Runtime permission dialogs (notifications on 13+) — accept them.
  for (let i = 0; i < 3; i++) {
    if (await phone.hasText('Allow').catch(() => false)) { await phone.tapText('Allow'); await sleep(1500); }
    else break;
  }
  const onboardingShots = [];
  const nextTexts = ['Next', 'Next', 'Next', 'Agree and continue'];
  for (let p = 0; p < 4; p++) {
    onboardingShots.push(await phone.shot(`onboarding-${p + 1}`));
    if (!(await phone.tapText(nextTexts[p]))) warn(`onboarding page ${p + 1}`, `"${nextTexts[p]}" not found`, onboardingShots);
    await sleep(1800);
  }
  if (!(await phone.waitText('No environments yet', { timeout: 60000 }))) {
    const ui = await phone.uiSummary().catch(() => []);
    throw new Error(`home empty state not reached. UI: ${ui.join(' | ').slice(0, 400)}`);
  }
  pass('onboarding', '4 pages walked, home empty state reached', [...onboardingShots, await phone.shot('home-empty')]);

  // ------------------------------------------------------------- phase 3 ---
  if (!(await phone.tapText('Create environment'))) throw new Error('Create environment button not found');
  if (!(await phone.waitText('Step 1 of 4', { timeout: 40000 }))) throw new Error('wizard step 1 not shown');
  await phone.shot('wizard-step1');
  const distroHits = [];
  for (const d of ALL_DISTROS) distroHits.push(`${d}=${await phone.hasText(d === 'arch' ? 'Arch' : d.slice(0, 3)).catch(() => false)}`);
  const foundCount = distroHits.filter((s) => s.endsWith('true')).length;
  if (foundCount === 6) pass('wizard-distros', `all 6 present: ${distroHits.join(', ')}`, [await phone.shot('wizard-step1')]);
  else fail('wizard-distros', `only ${foundCount}/6 distros visible: ${distroHits.join(', ')}`, [await phone.shot('wizard-step1')]);
  const longTail = [];
  for (const d of ['Void', 'NixOS', 'CentOS', 'openSUSE', 'Gentoo', 'Manjaro']) {
    if (await phone.hasText(d).catch(() => false)) longTail.push(d);
  }
  if (longTail.length === 0) pass('wizard-top6-only', 'no long-tail distros shown');
  else warn('wizard-top6-only', `long-tail distros visible: ${longTail.join(', ')}`);

  // Step 2: variants
  await phone.tapText('Alpine');
  await sleep(1000);
  await phone.tapText('Next');
  if (!(await phone.waitText('Step 2 of 4', { timeout: 30000 }))) fail('wizard-step2', 'variant step not shown');
  else {
    const hasMin = await phone.hasText('Minimal').catch(() => false);
    const hasXfce = await phone.hasText('XFCE').catch(() => false);
    (hasMin && hasXfce ? pass : fail)('wizard-variants', `Minimal=${hasMin} XFCE=${hasXfce}`, [await phone.shot('wizard-step2')]);
    await phone.tapText('Minimal');
    await sleep(1000);
  }

  // Step 3: account — EditText fields by class, ordered by y.
  await phone.tapText('Next');
  if (!(await phone.waitText('Step 3 of 4', { timeout: 30000 }))) fail('wizard-step3', 'account step not shown');
  else {
    const hasUser = await phone.hasText('Username').catch(() => false);
    const hasPass = await phone.hasText('Password').catch(() => false);
    (hasUser && hasPass ? pass : fail)('wizard-account-fields', `Username=${hasUser} Password=${hasPass}`, [await phone.shot('wizard-step3')]);

    // Validation: make the username invalid (digit start) → live error.
    const userField = await phone.findBounds(WIZ_USER).catch(() => null); // pre-filled default
    if (userField) {
      await phone.tap((userField[0] + userField[2]) / 2, (userField[1] + userField[3]) / 2);
      await sleep(700);
      for (let i = 0; i < 12; i++) await phone.keyevent(67); // DEL
      await phone.inputText('9bad');
      await sleep(1500);
      const err = (await phone.hasText('Must start with a letter').catch(() => false));
      (err ? pass : warn)('wizard-username-validation', `digit-start error shown=${err}`, [await phone.shot('wizard-step3-invalid')]);
      // Fix it back.
      await phone.tap((userField[0] + userField[2]) / 2, (userField[1] + userField[3]) / 2);
      for (let i = 0; i < 8; i++) await phone.keyevent(67);
      await phone.inputText(WIZ_USER);
      await sleep(700);
    } else {
      warn('wizard-username-validation', 'pre-filled username field not found');
    }

    // Password + confirm via the last two EditTexts.
    const edits = await phone.findEditTexts().catch(() => []);
    if (edits.length >= 3) {
      for (const e of edits.slice(1, 3)) {
        await phone.tap((e[0] + e[2]) / 2, (e[1] + e[3]) / 2);
        await sleep(500);
        await phone.inputText(WIZ_PASS);
      }
      await sleep(700);
      pass('wizard-password-filled', 'password + confirm typed', [await phone.shot('wizard-step3-filled')]);
    } else {
      warn('wizard-password-filled', `expected 3 EditText fields, saw ${edits.length}`);
    }
  }

  // Step 4: review
  await phone.tapText('Next');
  if (!(await phone.waitText('Step 4 of 4', { timeout: 30000 }))) fail('wizard-step4', 'review step not shown');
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
      if (!(await phone.waitText('Step 1 of 4', { timeout: 40000 }))) throw new Error('wizard did not open');
      await phone.tapText(label);
      await sleep(1000);
      await phone.tapText('Next');
      await phone.waitText('Step 2 of 4', { timeout: 30000 });
      await phone.tapText('Minimal');
      await sleep(1000);
      await phone.tapText('Next');
      await phone.waitText('Step 3 of 4', { timeout: 30000 });
      const edits = await phone.findEditTexts().catch(() => []);
      for (const e of edits.slice(Math.min(1, edits.length - 2), 3)) {
        await phone.tap((e[0] + e[2]) / 2, (e[1] + e[3]) / 2);
        await sleep(500);
        await phone.inputText(WIZ_PASS);
      }
      await sleep(700);
      await phone.tapText('Next');
      if (!(await phone.waitText('Step 4 of 4', { timeout: 30000 }))) throw new Error('review step not reached');
      if (!(await phone.tapText('Download & install'))) {
        const ui = await phone.uiSummary().catch(() => []);
        throw new Error(`Download & install button not found. UI: ${ui.join(' | ').slice(0, 300)}`);
      }
      phone.step(`install-${distro}`, 'running', 'install started; polling for Environment ready');
      let ready = false; let n = 0;
      const deadline = Date.now() + 25 * 60 * 1000;
      while (Date.now() < deadline && !ready) {
        await sleep(20000);
        n += 1;
        if (await phone.hasText('Environment ready').catch(() => false)) { ready = true; break; }
        if (await phone.hasText('failed', { exact: false }).catch(() => false)) break;
        if (n % 4 === 0) await phone.shot(`install-${distro}-progress`);
      }
      if (!ready) {
        const log = await phone.term('logcat -d -s OpenVMApp SetupForegroundService 2>/dev/null | tail -c 400', { timeout: 45000 }).catch(() => '');
        throw new Error(`install did not finish in 25 min. Last log:\n${log}`);
      }
      pass(`install-${distro}`, `Environment ready in ${Math.round((Date.now() - t0) / 1000)}s`, [await phone.shot(`install-${distro}-ready`)]);

      // In-app terminal: open it and type whoami/id through the page keyboard.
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
        pass(`install-${distro}-terminal`, 'terminal opened, whoami/id typed', [await phone.shot(`install-${distro}-terminal`)]);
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
    await launchApp();
    await sleep(1500);
    if (await phone.tapText('Settings')) {
      await sleep(2000);
      pass('settings-open', 'settings tab opened', [await phone.shot('settings')]);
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
  const crashLines = await phone.crashLineCount().catch(() => -1);
  if (crashLines === 0) pass('no-crashes', 'crash buffer empty');
  else if (crashLines < 0) warn('no-crashes', 'crash buffer unreadable');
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
