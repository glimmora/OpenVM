// SPDX-License-Identifier: MIT
// Wasmdroid E2E driver: drives the local wasmdroid page (http://127.0.0.1:8497)
// with Playwright — boots the Android phone, installs an APK, taps the screen
// through the root terminal (`input tap`), and reads the Android UI through
// `uiautomator dump` (text + bounds of every node), also via the terminal.
//
// Terminal mechanics (android-wterm): a hidden <textarea> captures keys, the
// output renders into .term-row elements. We focus the terminal box, type with
// the keyboard and read .term-row textContent. Command round-trips are guarded
// with unique end-markers (echo __E<n>__).
import { chromium } from 'playwright';
import fs from 'node:fs';
import path from 'node:path';

const SITE = process.env.WASMDROID_URL || 'http://127.0.0.1:8497/';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export class Phone {
  constructor(page, outDir) {
    this.page = page;
    this.out = outDir;
    this.shotNo = 0;
    this.termSeq = 0;
    this.termReady = false;
    this.report = { steps: [], startedAt: new Date().toISOString() };
  }

  static async launch(outDir) {
    fs.rmSync(outDir, { recursive: true, force: true });
    fs.mkdirSync(outDir, { recursive: true });
    const browser = await chromium.launch({
      headless: true,
      args: [
        '--no-sandbox',
        '--disable-dev-shm-usage',
        '--enable-unsafe-swiftshader',
        '--window-size=1920,1080',
      ],
    });
    const ctx = await browser.newContext({ viewport: { width: 1920, height: 1080 } });
    const page = await ctx.newPage();
    page.on('console', (m) => logLine(outDir, 'console.log', `[${m.type()}] ${m.text()}`));
    page.on('pageerror', (e) => logLine(outDir, 'pageerrors.log', String(e)));
    const phone = new Phone(page, outDir);
    phone.browser = browser;
    return phone;
  }

  // ---------------------------------------------------------------- page ----
  async goto() {
    await this.page.goto(SITE, { waitUntil: 'domcontentloaded', timeout: 90000 });
    // Either the Start button appears, or the page reports why it cannot run
    // (e.g. "no JSPI" on a Chromium older than 137).
    const t0 = Date.now();
    while (Date.now() - t0 < 30000) {
      const state = await this.page.evaluate(() => {
        const start = document.getElementById('start');
        const visible = !!(start && start.offsetParent);
        const bodyText = document.body.innerText || '';
        const cannotRun = /cannot run wasmdroid/i.test(bodyText) ? bodyText.match(/.{0,80}cannot run wasmdroid.{0,200}/is)?.[0] : null;
        return { visible, cannotRun, jspi: typeof WebAssembly.promising === 'function' };
      }).catch(() => ({ visible: false, cannotRun: null, jspi: null }));
      if (state.visible) return;
      if (state.cannotRun) {
        throw new Error(`wasmdroid page refuses this browser (JSPI=${state.jspi}): ${state.cannotRun.replace(/\s+/g, ' ').slice(0, 300)}`);
      }
      await sleep(1000);
    }
    throw new Error('#start never became visible (30s). See screenshot.');
  }

  async startPhone() {
    await this.page.click('#start');
  }

  async shot(name) {
    this.shotNo += 1;
    const file = `${String(this.shotNo).padStart(3, '0')}-${name}.png`;
    try {
      await this.page.screenshot({ path: path.join(this.out, file), timeout: 20000 });
    } catch (e) {
      logLine(this.out, 'shots.log', `shot ${file} failed: ${e.message}`);
    }
    return file;
  }

  step(name, status, detail = '', shots = []) {
    this.report.steps.push({ name, status, detail: String(detail).slice(0, 4000), shots, at: new Date().toISOString() });
    logLine(this.out, 'steps.log', `[${status}] ${name} :: ${String(detail).slice(0, 300)}`);
  }

  // ------------------------------------------------------------ terminal ----
  async openTerminal() {
    if (this.termReady) return;
    // The Terminal button appears once the phone is up; retry while booting.
    for (let i = 0; i < 90; i++) {
      const visible = await this.page.evaluate(() => {
        const b = document.getElementById('row-term');
        return !!(b && b.offsetParent);
      }).catch(() => false);
      if (visible) break;
      await sleep(5000);
    }
    await this.page.click('#row-term', { timeout: 10000 });
    // The terminal panel: an element holding .term-row children (or a textarea console).
    await this.page.waitForFunction(
      () => document.querySelectorAll('.term-row').length > 0 || document.querySelector('.wterm, [class*="term-box"]'),
      { timeout: 20000 },
    ).catch(() => {});
    this.termReady = true;
  }

  async termText() {
    return this.page.evaluate(() => {
      const rows = Array.from(document.querySelectorAll('.term-row'));
      if (rows.length) return rows.map((r) => r.textContent).join('\n');
      const box = document.querySelector('[class*="term-box"], .wterm');
      return box ? box.textContent : '';
    }).catch(() => '');
  }

  /** Type a command into the root terminal, wait for its end-marker, return the new output. */
  async term(cmd, { timeout = 45000, quiet = false } = {}) {
    await this.openTerminal();
    const before = await this.termText();
    const marker = `__E${++this.termSeq}__`;
    // Focus the terminal box, then type.
    await this.page.mouse.click(960, 900); // terminal panel area (right side, lower half)
    await this.page.keyboard.type(`${cmd}; echo ${marker}`, { delay: 8 });
    await this.page.keyboard.press('Enter');
    const t0 = Date.now();
    let text = '';
    while (Date.now() - t0 < timeout) {
      text = await this.termText();
      if (text.includes(marker)) break;
      await sleep(700);
    }
    const after = text.includes(marker) ? text : `${await this.termText()}\n[TIMEOUT waiting for ${marker}]`;
    // Output = lines after the last occurrence of the echoed command line.
    const cmdEcho = `${cmd}; echo ${marker}`;
    let out = after;
    const at = after.lastIndexOf(cmdEcho.slice(0, Math.min(40, cmdEcho.length)));
    if (at >= 0) out = after.slice(at + cmdEcho.length);
    out = out.replace(new RegExp(`${marker}\\s*$`), '').trim();
    if (!quiet && out.length > 6000) out = `${out.slice(0, 3000)}\n…[truncated]…\n${out.slice(-2500)}`;
    return out;
  }

  // ---------------------------------------------------------- phone input ---
  /** Tap phone screen coordinates through the root terminal (precise, no scaling). */
  async tap(x, y) {
    return this.term(`input tap ${Math.round(x)} ${Math.round(y)}`, { timeout: 15000, quiet: true });
  }

  /** Type text into the focused Android field via the shell (spaces as %s). */
  async inputText(text) {
    return this.term(`input text '${String(text).replace(/ /g, '%s')}'`, { timeout: 15000, quiet: true });
  }

  async keyevent(code) {
    return this.term(`input keyevent ${code}`, { timeout: 15000, quiet: true });
  }

  // --------------------------------------------------------------- UI dump --
  /** uiautomator dump → parsed node list [{text, desc, rid, cls, bounds, clickable}] */
  async uiNodes({ timeout = 30000 } = {}) {
    const out = await this.term('uiautomator dump /sdcard/uidump.xml >/dev/null 2>&1; cat /sdcard/uidump.xml 2>/dev/null', { timeout, quiet: true });
    if (!out.includes('<node')) return null;
    const nodes = [];
    const re = /<node[^>]*?text="([^"]*)"[^>]*?resource-id="([^"]*)"[^>]*?class="([^"]*)"[^>]*?package="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?clickable="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/g;
    let m;
    while ((m = re.exec(out))) {
      nodes.push({
        text: unescapeXml(m[1]), rid: m[2], cls: m[3], pkg: m[4],
        desc: unescapeXml(m[5]), clickable: m[6] === 'true',
        x1: +m[7], y1: +m[8], x2: +m[9], y2: +m[10],
      });
    }
    return nodes;
  }

  uiTexts(nodes) {
    return (nodes || []).map((n) => ({ label: n.text || n.desc, n })).filter((x) => x.label);
  }

  findNode(nodes, what, { exact = false } = {}) {
    const all = this.uiTexts(nodes);
    return all.find((x) => (exact ? x.label === what : x.label.includes(what)) && x.n.pkg !== 'com.android.systemui') || null;
  }

  /** Find a node by text/content-desc and tap its center. */
  async tapText(what, { exact = false, timeout = 15000, from = null } = {}) {
    const nodes = from || (await this.uiNodes());
    const hit = this.findNode(nodes, what, { exact });
    if (!hit) return false;
    await this.tap((hit.n.x1 + hit.n.x2) / 2, (hit.n.y1 + hit.n.y2) / 2);
    return true;
  }

  /** Poll the UI until a text appears (or timeout). Returns nodes or null. */
  async waitText(what, { timeout = 60000, exact = false, interval = 3500 } = {}) {
    const t0 = Date.now();
    while (Date.now() - t0 < timeout) {
      const nodes = await this.uiNodes({ timeout: 25000 });
      if (nodes && this.findNode(nodes, what, { exact })) return nodes;
      await sleep(interval);
    }
    return null;
  }

  /** Dump the current UI's texts into the report (for offline debugging). */
  dumpUi(nodes, label) {
    const texts = this.uiTexts(nodes).map((x) => `${x.n.cls.split('.').pop()}${x.n.clickable ? '*' : ''} "${x.label.slice(0, 60)}" [${x.n.x1},${x.n.y1}]`);
    logLine(this.out, 'ui-dumps.log', `\n=== ${label} (${new Date().toISOString()}) ===\n${texts.join('\n')}`);
    return texts;
  }

  // ------------------------------------------------------------- shell io ---
  async shellOK(cmd, { timeout = 30000 } = {}) {
    const out = await this.term(`${cmd} && echo __OK__ || echo __FAIL__`, { timeout, quiet: true });
    return { ok: out.includes('__OK__'), out };
  }

  async logcrashes() {
    return this.term('logcat -d -b crash 2>/dev/null | tail -n 80', { timeout: 30000, quiet: true });
  }

  async close() {
    try { await this.browser.close(); } catch {}
    this.report.finishedAt = new Date().toISOString();
    fs.writeFileSync(path.join(this.out, 'report.json'), JSON.stringify(this.report, null, 2));
  }
}

function logLine(outDir, file, line) {
  fs.appendFileSync(path.join(outDir, file), `${line}\n`);
}

function unescapeXml(s) {
  return s.replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
}

export { sleep };
