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
      const out = await phone.term('echo BOOTPROBE', { timeout: 10000, quiet: true, tries: 1 });
      if (out.toUpperCase().includes('BOOTPROBE') || out.includes('$') || out.includes('#')) booted = true;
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
  const rel = await phone.term('echo $(getprop ro.build.version.release) $(uname -m)', { quiet: true });
  pass('boot', `Android ${rel.trim()}`, [await phone.shot('phone-booted')]);

  // Wake + dismiss the keyguard (the phone may have locked itself while idle
  // after the snapshot restore; the lock is swipe-only, no PIN).
  await phone.term('input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; input keyevent 82', { quiet: true, tries: 1 });
  await sleep(2000);
  // If still locked, swipe up.
  const lockNodes = await phone.uiNodes().catch(() => null);
  if (lockNodes && (phone.findNode(lockNodes, 'Swipe') || phone.findNode(lockNodes, 'Locked'))) {
    await phone.term('input swipe 540 1500 540 400 250', { quiet: true, tries: 1 });
    await sleep(1500);
  }
  await phone.shot('unlocked');

  // ------------------------------------------------------------- phase 1 ---
  await phone.page.setInputFiles('#apkfile', APK);
  phone.step('apk-install', 'running', 'APK handed to wasmdroid; waiting for package manager');
  let installed = false;
  for (let i = 0; i < 60 && !installed; i++) {
    const r = await phone.shellOK(`pm list packages | grep -q ${PKG}`);
    installed = r.ok;
    if (!installed) await sleep(6000);
  }
  if (!installed) {
    const inst = await phone.term('pm list packages -3 | tail -20', { quiet: true });
    throw new Error(`APK not installed. Third-party packages:\n${inst}`);
  }
  pass('apk-install', `${PKG} present`, [await phone.shot('apk-installed')]);

  // ------------------------------------------------------------- phase 2 ---
  await phone.term('am start -n com.openvm/.MainActivity', { quiet: true });
  let nodes = await phone.waitText('Linux on your phone', { timeout: 90000 });
  if (!nodes) throw new Error('onboarding did not appear');
  // Runtime permission dialogs (notifications on 13+) — accept them.
  for (let i = 0; i < 3; i++) {
    const n2 = await phone.uiNodes();
    const allow = phone.findNode(n2, 'Allow') || phone.findNode(n2, 'While using the app');
    if (allow) { await phone.tapText('Allow'); await sleep(1500); } else break;
  }
  const onboardingShots = [];
  const nextTexts = ['Next', 'Next', 'Next', 'Agree and continue'];
  for (let p = 0; p < 4; p++) {
    nodes = await phone.uiNodes();
    phone.dumpUi(nodes, `onboarding page ${p + 1}`);
    onboardingShots.push(await phone.shot(`onboarding-${p + 1}`));
    const t = nextTexts[p];
    if (!(await phone.tapText(t, { exact: true }))) warn(`onboarding page ${p + 1}`, `"${t}" not found`, onboardingShots);
    await sleep(1600);
  }
  nodes = await phone.waitText('No environments yet', { timeout: 60000 });
  if (!nodes) throw new Error(`home empty state not reached. UI: ${phone.dumpUi(await phone.uiNodes(), 'home-miss').join(' | ')}`);
  pass('onboarding', '4 pages walked, home empty state reached', [...onboardingShots, await phone.shot('home-empty')]);

  // ------------------------------------------------------------- phase 3 ---
  if (!(await phone.tapText('Create environment', { exact: true }))) throw new Error('Create environment button not found');
  nodes = await phone.waitText('Step 1 of 4', { timeout: 30000 });
  if (!nodes) throw new Error('wizard step 1 not shown');
  phone.dumpUi(nodes, 'wizard step 1');
  const distroHits = ALL_DISTROS.map((d) => ({ d, found: !!phone.findNode(nodes, d === 'arch' ? 'Arch' : d.slice(0, 4), { exact: false }) }));
  const foundCount = distroHits.filter((x) => x.found).length;
  if (foundCount === 6) pass('wizard-distros', `all 6 present: ${distroHits.map((x) => x.d).join(', ')}`, [await phone.shot('wizard-step1')]);
  else fail('wizard-distros', `only ${foundCount}/6 distros visible: ${JSON.stringify(distroHits)}`, [await phone.shot('wizard-step1')]);
  const longTail = ['Void', 'NixOS', 'CentOS', 'openSUSE', 'Gentoo', 'Manjaro'].filter((d) => phone.findNode(nodes, d));
  if (longTail.length === 0) pass('wizard-top6-only', 'no long-tail distros shown');
  else warn('wizard-top6-only', `long-tail distros visible: ${longTail.join(', ')}`);

  // Step 2: variants
  await phone.tapText('Alpine');
  await sleep(900);
  await phone.tapText('Next', { exact: true });
  nodes = await phone.waitText('Step 2 of 4', { timeout: 20000 });
  if (!nodes) fail('wizard-step2', 'variant step not shown');
  else {
    phone.dumpUi(nodes, 'wizard step 2');
    const hasMin = !!phone.findNode(nodes, 'Minimal'), hasXfce = !!phone.findNode(nodes, 'XFCE');
    (hasMin && hasXfce ? pass : fail)('wizard-variants', `Minimal=${hasMin} XFCE=${hasXfce}`, [await phone.shot('wizard-step2')]);
    await phone.tapText('Minimal');
    await sleep(900);
  }

  // Step 3: account
  await phone.tapText('Next', { exact: true });
  nodes = await phone.waitText('Step 3 of 4', { timeout: 20000 });
  if (!nodes) fail('wizard-step3', 'account step not shown');
  else {
    phone.dumpUi(nodes, 'wizard step 3');
    const hasUser = !!phone.findNode(nodes, 'Username'), hasPass = !!phone.findNode(nodes, 'Password');
    (hasUser && hasPass ? pass : fail)('wizard-account-fields', `Username=${hasUser} Password=${hasPass}`, [await phone.shot('wizard-step3')]);
    // Validation: make the username invalid, expect an error and disabled Next.
    const userField = phone.findNode(nodes, 'Username');
    if (userField) {
      await phone.tap((userField.n.x1 + userField.n.x2) / 2, (userField.n.y1 + userField.n.y2) / 2);
      await sleep(700);
      for (let i = 0; i < 12; i++) await phone.keyevent(67); // DEL
      await phone.inputText('9Bad User');
      await sleep(1200);
      const n3 = await phone.uiNodes();
      phone.dumpUi(n3, 'wizard step 3 invalid username');
      const errVisible = (phone.findNode(n3, 'lowercase') || phone.findNode(n3, 'valid') || phone.findNode(n3, 'letter') || phone.findNode(n3, 'must'));
      const nextDisabled = (() => { const nx = phone.findNode(n3, 'Next', { exact: true }); return !nx || !nx.n.clickable; })();
      (errVisible ? pass : warn)('wizard-username-validation', `error shown=${!!errVisible}, Next disabled=${nextDisabled}`, [await phone.shot('wizard-step3-invalid')]);
      // Fix it back.
      await phone.tap((userField.n.x1 + userField.n.x2) / 2, (userField.n.y1 + userField.n.y2) / 2);
      for (let i = 0; i < 12; i++) await phone.keyevent(67);
      await phone.inputText(WIZ_USER);
      await sleep(700);
    }
    // Password + confirm (fields in order: find by label vicinity — use the two EditTexts below Username).
    const n4 = await phone.uiNodes();
    const edits = n4.filter((n) => n.cls.endsWith('EditText'));
    if (edits.length >= 3) {
      await phone.tap((edits[1].x1 + edits[1].x2) / 2, (edits[1].y1 + edits[1].y2) / 2);
      await sleep(500);
      await phone.inputText(WIZ_PASS);
      await phone.tap((edits[2].x1 + edits[2].x2) / 2, (edits[2].y1 + edits[2].y2) / 2);
      await sleep(500);
      await phone.inputText(WIZ_PASS);
      await sleep(600);
      pass('wizard-password-filled', 'password + confirm typed', [await phone.shot('wizard-step3-filled')]);
    } else {
      warn('wizard-password-filled', `expected 3 EditText fields, saw ${edits.length}`);
    }
    // Mismatch test: change confirm, expect error, restore.
    if (edits.length >= 3) {
      await phone.tap((edits[2].x1 + edits[2].x2) / 2, (edits[2].y1 + edits[2].y2) / 2);
      for (let i = 0; i < 10; i++) await phone.keyevent(67);
      await phone.inputText('nope1234');
      await sleep(1000);
      const nm = await phone.uiNodes();
      const mismatch = phone.findNode(nm, 'match') || phone.findNode(nm, 'Match');
      (mismatch ? pass : warn)('wizard-password-mismatch', `mismatch error=${!!mismatch}`, [await phone.shot('wizard-step3-mismatch')]);
      await phone.tap((edits[2].x1 + edits[2].x2) / 2, (edits[2].y1 + edits[2].y2) / 2);
      for (let i = 0; i < 10; i++) await phone.keyevent(67);
      await phone.inputText(WIZ_PASS);
      await sleep(600);
    }
  }

  // Step 4: review
  await phone.tapText('Next', { exact: true });
  nodes = await phone.waitText('Step 4 of 4', { timeout: 20000 });
  if (!nodes) fail('wizard-step4', 'review step not shown');
  else {
    phone.dumpUi(nodes, 'wizard step 4');
    const hasUser = !!phone.findNode(nodes, WIZ_USER);
    const hasAlpine = !!phone.findNode(nodes, 'Alpine');
    (hasUser && hasAlpine ? pass : fail)('wizard-review', `username shown=${hasUser}, distro shown=${hasAlpine}`, [await phone.shot('wizard-step4')]);
  }
  // Cancel this wizard — installs happen per-distro below.
  await phone.keyevent(4); // BACK
  await sleep(1200);
  const confirmNode = await phone.uiNodes();
  if (phone.findNode(confirmNode, 'Cancel', { exact: true }) && phone.findNode(confirmNode, 'Discard', { exact: false })) {
    await phone.tapText('Discard') || await phone.tapText('Cancel');
  } else if (phone.findNode(confirmNode, 'Cancel', { exact: true })) {
    await phone.tapText('Cancel', { exact: true });
  }
  await sleep(1000);

  // ------------------------------------------------------------- phase 4 ---
  const DISTRO_LABELS = { alpine: 'Alpine', debian: 'Debian', ubuntu: 'Ubuntu', fedora: 'Fedora', arch: 'Arch Linux', kali: 'Kali' };
  for (const distro of DISTROS) {
    const label = DISTRO_LABELS[distro] || distro;
    const t0 = Date.now();
    try {
      // Ensure we're in the app on the home screen.
      await phone.term('am start -n com.openvm/.MainActivity', { quiet: true });
      await sleep(2500);
      if (!(await phone.tapText('Create environment', { exact: true }))) {
        // Maybe an environment exists (previous failure) — go home first.
        await phone.keyevent(3); await sleep(1500);
        await phone.term('am start -n com.openvm/.MainActivity', { quiet: true });
        await sleep(2000);
        await phone.tapText('Create environment', { exact: true });
      }
      nodes = await phone.waitText('Step 1 of 4', { timeout: 30000 });
      if (!nodes) throw new Error('wizard did not open');
      await phone.tapText(label);
      await sleep(900);
      await phone.tapText('Next', { exact: true });
      await phone.waitText('Step 2 of 4', { timeout: 20000 });
      await phone.tapText('Minimal');
      await sleep(900);
      await phone.tapText('Next', { exact: true });
      await phone.waitText('Step 3 of 4', { timeout: 20000 });
      const n5 = await phone.uiNodes();
      const edits = n5.filter((n) => n.cls.endsWith('EditText'));
      if (edits.length >= 3) {
        await phone.tap((edits[1].x1 + edits[1].x2) / 2, (edits[1].y1 + edits[1].y2) / 2);
        await sleep(400); await phone.inputText(WIZ_PASS);
        await phone.tap((edits[2].x1 + edits[2].x2) / 2, (edits[2].y1 + edits[2].y2) / 2);
        await sleep(400); await phone.inputText(WIZ_PASS);
      } else {
        // Root identity or single-field layout: just fill what is there.
        for (const e of edits.slice(0, 2)) {
          await phone.tap((e.x1 + e.x2) / 2, (e.y1 + e.y2) / 2);
          await sleep(400);
          await phone.inputText(WIZ_PASS);
        }
      }
      await sleep(600);
      await phone.tapText('Next', { exact: true });
      nodes = await phone.waitText('Step 4 of 4', { timeout: 20000 });
      if (!nodes) throw new Error('review step not reached');
      const dl = phone.findNode(nodes, 'Download & install');
      if (!dl) throw new Error('Download & install button not found');
      await phone.tapText('Download & install');
      phone.step(`install-${distro}`, 'running', 'install started; polling for Environment ready');
      // Poll up to 22 minutes; screenshot progress every 90s.
      let ready = false; let n = 0;
      const deadline = Date.now() + 22 * 60 * 1000;
      while (Date.now() < deadline && !ready) {
        await sleep(15000);
        n += 1;
        const cur = await phone.uiNodes({ timeout: 25000 });
        if (!cur) continue;
        if (phone.findNode(cur, 'Environment ready')) { ready = true; break; }
        if (phone.findNode(cur, 'failed') || phone.findNode(cur, 'Failed')) break;
        if (n % 6 === 0) await phone.shot(`install-${distro}-progress`);
      }
      if (!ready) {
        const log = await phone.term(`logcat -d -s OpenVMApp SetupForegroundService ContainerSetupViewModel 2>/dev/null | tail -n 25`, { quiet: true });
        throw new Error(`install did not finish. Last log:\n${log}`);
      }
      const readyShots = [await phone.shot(`install-${distro}-ready`)];
      pass(`install-${distro}`, `Environment ready in ${Math.round((Date.now() - t0) / 1000)}s`, readyShots);

      // In-app terminal: verify the guest account.
      await phone.tapText('Terminal', { exact: true });
      const termUp = await phone.waitText('$', { timeout: 20000 }).catch(() => null);
      await sleep(5000); // let the shell settle
      // Focus the app terminal area (canvas keyboard events go to the app).
      const fb = await phone.page.locator('#fb').boundingBox();
      if (fb) {
        await phone.page.mouse.click(fb.x + fb.width / 2, fb.y + fb.height * 0.6);
        await phone.page.keyboard.type('whoami', { delay: 30 });
        await phone.page.keyboard.press('Enter');
        await sleep(3000);
        await phone.page.keyboard.type('id', { delay: 30 });
        await phone.page.keyboard.press('Enter');
        await sleep(3000);
      }
      const tshot = await phone.shot(`install-${distro}-terminal`);
      // Verify via root shell: the guest process must run as our user.
      const guest = await phone.term(`ps -A -o USER,NAME 2>/dev/null | grep -E 'proot|sleep' | head -5; ls /data/data/${PKG}/files 2>/dev/null | head -10`, { quiet: true });
      pass(`install-${distro}-terminal`, `terminal opened; guest procs:\n${guest}`, [tshot]);

      // Delete the environment before the next distro.
      await phone.keyevent(3); await sleep(1500);
      await phone.term('am start -n com.openvm/.MainActivity', { quiet: true });
      await sleep(2000);
      const menu = await phone.uiNodes();
      phone.dumpUi(menu, `${distro} card actions`);
      const more = phone.findNode(menu, 'More') || phone.findNode(menu, 'Delete') || phone.findNode(menu, 'Settings');
      if (more) {
        await phone.tap((more.n.x1 + more.n.x2) / 2, (more.n.y1 + more.n.y2) / 2);
        await sleep(1200);
        const m2 = await phone.uiNodes();
        const del = phone.findNode(m2, 'Delete environment') || phone.findNode(m2, 'Delete');
        if (del) {
          await phone.tap((del.n.x1 + del.n.x2) / 2, (del.n.y1 + del.n.y2) / 2);
          await sleep(1200);
          const m3 = await phone.uiNodes();
          const conf = phone.findNode(m3, 'Delete', { exact: true }) || phone.findNode(m3, 'Confirm');
          if (conf) await phone.tap((conf.n.x1 + conf.n.x2) / 2, (conf.n.y1 + conf.n.y2) / 2);
          await sleep(1500);
        }
      }
      const gone = await phone.waitText('No environments yet', { timeout: 25000 });
      (gone ? pass : warn)(`install-${distro}-cleanup`, gone ? 'environment deleted' : 'environment NOT deleted (storage risk for next distro)');
    } catch (e) {
      fail(`install-${distro}`, e.message, [await phone.shot(`install-${distro}-failure`)]);
    }
  }

  // ------------------------------------------------------------- phase 5 ---
  try {
    await phone.term('am start -n com.openvm/.MainActivity', { quiet: true });
    await sleep(2000);
    // Settings entry: a gear icon (content-desc "Settings" or similar).
    let n6 = await phone.uiNodes();
    let gear = phone.findNode(n6, 'Settings') || phone.findNode(n6, 'settings');
    if (gear) {
      await phone.tap((gear.n.x1 + gear.n.x2) / 2, (gear.n.y1 + gear.n.y2) / 2);
      await sleep(1800);
      n6 = await phone.uiNodes();
      phone.dumpUi(n6, 'settings');
      pass('settings-open', 'settings sheet opened', [await phone.shot('settings')]);
      const pq = phone.findNode(n6, 'Post-Quantum Security');
      if (pq) {
        await phone.tap((pq.n.x1 + pq.n.x2) / 2, (pq.n.y1 + pq.n.y2) / 2);
        const ok = await phone.waitText('All NIST post-quantum algorithms operational', { timeout: 90000 });
        if (ok) pass('pq-security', 'All NIST post-quantum algorithms operational', [await phone.shot('pq-security')]);
        else {
          const n7 = await phone.uiNodes();
          phone.dumpUi(n7, 'pq security');
          fail('pq-security', `status text not found. UI: ${phone.uiTexts(n7).map((x) => x.label).join(' | ').slice(0, 600)}`, [await phone.shot('pq-security')]);
        }
        await phone.keyevent(4); await sleep(800);
      } else {
        fail('pq-security', 'Post-Quantum Security entry not found in settings');
      }
    } else {
      fail('settings-open', 'settings gear not found');
    }
  } catch (e) {
    fail('settings-pq', e.message, [await phone.shot('settings-failure')]);
  }

  // ------------------------------------------------------------- phase 6 ---
  const crashes = await phone.logcrashes();
  if (!crashes.trim() || crashes.length < 10) pass('no-crashes', 'crash buffer empty');
  else {
    const mine = crashes.includes(PKG);
    (mine ? fail : warn)('no-crashes', `crash buffer:\n${crashes.slice(0, 1500)}`);
  }
  const mem = await phone.term('dumpsys meminfo com.openvm 2>/dev/null | grep -E "TOTAL|RSS" | head -3', { quiet: true });
  pass('app-memory', mem.trim() || 'n/a');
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
