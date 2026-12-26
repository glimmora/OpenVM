// SPDX-License-Identifier: MIT
// Wasmdroid E2E driver: drives the local wasmdroid page (http://127.0.0.1:8497)
// with Playwright — boots the Android phone, installs an APK, taps the screen
// through the root terminal (`input tap`), and reads both the Android UI
// (uiautomator dump) and the terminal output (OCR of the terminal panel —
// wterm paints its output onto a canvas, so there is no DOM text to read).
//
// Terminal mechanics (android-wterm): a hidden <textarea> captures keys while
// the panel renders to canvas. We focus the panel by clicking it, clear any
// leftover line with Ctrl+C + Enter, type with a per-key delay, and read the
// panel by clipping a screenshot and running tesseract on it. Command
// round-trips are guarded with OCR-friendly end-markers (RR<n>KK).
import { chromium } from 'playwright';
import fs from 'node:fs';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const SITE = process.env.WASMDROID_URL || 'http://127.0.0.1:8497/';
const SERVER_LOG = new URL('__log', SITE).href;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const execFileP = promisify(execFile);

export class Phone {
  constructor(page, outDir) {
    this.page = page;
    this.out = outDir;
    this.shotNo = 0;
    this.termSeq = 0;
    this.termReady = false;
    this.termBox = null; // bounding box of the terminal panel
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

  /** Server-side progress: how many erofs reads, wisp connections, last activity. */
  async serverProgress() {
    try {
      const res = await this.page.request.get(SERVER_LOG, { timeout: 5000 });
      const log = await res.json();
      const erofs = log.filter((e) => e.url.includes('erofs'));
      const wisp = log.filter((e) => e.url.includes('wisp'));
      return { reads: erofs.length, lastReadAt: erofs.length ? erofs[erofs.length - 1].t : 0, wisp: wisp.length, last: log.length ? log[log.length - 1].t : 0 };
    } catch {
      return null;
    }
  }

  // ------------------------------------------------------------ terminal ----
  /** Ensure the Terminal panel is open (idempotent — reopens if closed). */
  async openTerminal() {
    const state = async () => this.page.evaluate(() => {
      const rows = document.querySelectorAll('.term-row');
      const b = document.getElementById('row-term');
      return {
        rowsVisible: !!(rows.length && rows[0].offsetParent),
        btnVisible: !!(b && b.offsetParent),
      };
    }).catch(() => ({ rowsVisible: false, btnVisible: false }));

    let s = await state();
    if (s.rowsVisible) { this.termReady = true; return; }
    for (let i = 0; i < 480 && !s.btnVisible; i++) { // up to 40 min while booting
      await sleep(5000);
      s = await state();
      if (s.rowsVisible) { this.termReady = true; return; }
    }
    await this.page.click('#row-term', { timeout: 10000 });
    for (let i = 0; i < 10; i++) {
      await sleep(500);
      s = await state();
      if (s.rowsVisible) break;
    }
    this.termReady = s.rowsVisible;
  }

  async refreshTermBox() {
    this.termBox = await this.page.evaluate(() => {
      const row = document.querySelector('.term-row');
      const box = row
        ? row.closest('section, aside, div')
        : document.querySelector('[class*="term-box"]');
      if (!box) return null;
      const r = box.getBoundingClientRect();
      return { x: r.x, y: r.y, width: r.width, height: r.height };
    }).catch(() => null);
    if (!this.termBox) {
      // Fallback: right-hand panel area on a 1920x1080 page.
      this.termBox = { x: 640, y: 60, width: 1240, height: 900 };
    }
  }

  /** Screenshot the terminal panel and OCR it. */
  async termRead() {
    await this.refreshTermBox();
    const clip = {
      x: Math.max(0, this.termBox.x),
      y: Math.max(0, this.termBox.y),
      width: Math.min(this.termBox.width, 1920 - this.termBox.x),
      height: Math.min(this.termBox.height, 1080 - this.termBox.y),
    };
    const file = path.join(this.out, '_term.png');
    await this.page.screenshot({ path: file, clip, timeout: 15000 });
    try {
      const { stdout } = await execFileP('tesseract', [file, 'stdout', '--psm', '6'], { timeout: 20000 });
      return stdout;
    } catch (e) {
      return '';
    }
  }

  /** Focus the terminal input. Strategy 0: real click on the console rows.
   *  1: run-2's working coordinate. 2: verified JS textarea focus. */
  async focusTerminal(strategy = 0) {
    if (strategy === 0) {
      try {
        const row = this.page.locator('.term-row').first();
        if (await row.count()) {
          await row.click({ timeout: 3000, force: true });
          return;
        }
      } catch { /* fall through */ }
    }
    if (strategy <= 1) {
      await this.page.mouse.click(960, 900);
      return;
    }
    const ok = await this.page.evaluate(() => {
      const host = document.querySelector('[class*="term"]');
      const ta = host && host.querySelector('textarea');
      if (!ta) return false;
      ta.focus();
      return document.activeElement === ta;
    }).catch(() => false);
    if (!ok) await this.page.mouse.click(960, 900);
  }

  /**
   * Type a command into the root terminal, wait for its OCR-friendly marker,
   * and return the OCR'd new output.
   */
  async term(cmd, { timeout = 60000, quiet = false, tries = 2 } = {}) {
    await this.openTerminal();
    for (let attempt = 0; attempt < Math.max(1, tries); attempt++) {
      const seq = ++this.termSeq;
      const marker = `RR${seq}KK`;
      const before = await this.termRead().catch(() => '');
      // Focus the terminal, clear any leftover line, then insert the text
      // (wterm reads printable input from the textarea's input events, so
      // insertText delivers whole runs reliably; Enter stays a key event).
      await this.focusTerminal(attempt);
      await this.page.keyboard.press('Control+c');
      await this.page.keyboard.press('Enter');
      await sleep(400);
      await this.page.keyboard.insertText(cmd);
      await this.page.keyboard.insertText(`;echo ${marker}`);
      await this.page.keyboard.press('Enter');
      const t0 = Date.now();
      let text = '';
      while (Date.now() - t0 < timeout) {
        text = await this.termRead().catch(() => '');
        const m = fuzzyRe(marker);
        const hits = [...text.matchAll(m)];
        if (hits.length) {
          let out = text.slice(0, hits[hits.length - 1].index);
          // Trim the echoed command prefix when the OCR kept it readable.
          const echo = cmd.slice(0, Math.min(20, cmd.length)).toLowerCase();
          const at = out.toLowerCase().lastIndexOf(echo);
          if (at >= 0) out = out.slice(at + echo.length);
          out = out.trim();
          if (!quiet && out.length > 6000) out = `${out.slice(0, 3000)}\n…[truncated]…\n${out.slice(-2500)}`;
          return out;
        }
        await sleep(900);
      }
      logLine(this.out, 'term.log', `[attempt ${attempt + 1}] marker ${marker} not seen for: ${cmd}\n--- OCR ---\n${text.slice(0, 1500)}`);
    }
    throw new Error(`terminal command timed out: ${cmd.slice(0, 80)}`);
  }

  // ---------------------------------------------------------- phone input ---
  /** Tap phone screen coordinates through the root terminal (precise, no scaling). */
  async tap(x, y) {
    return this.term(`input tap ${Math.round(x)} ${Math.round(y)}`, { timeout: 20000, quiet: true, tries: 1 });
  }

  /** Type text into the focused Android field via the shell (spaces as %s). */
  async inputText(text) {
    return this.term(`input text '${String(text).replace(/ /g, '%s')}'`, { timeout: 20000, quiet: true, tries: 1 });
  }

  async keyevent(code) {
    return this.term(`input keyevent ${code}`, { timeout: 20000, quiet: true, tries: 1 });
  }

  // --------------------------------------------------------------- UI dump --
  /** uiautomator dump → parsed node list [{text, desc, rid, cls, bounds, clickable}] */
  async uiNodes({ timeout = 40000 } = {}) {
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
  async tapText(what, { exact = false, from = null } = {}) {
    const nodes = from || (await this.uiNodes());
    const hit = this.findNode(nodes, what, { exact });
    if (!hit) return false;
    await this.tap((hit.n.x1 + hit.n.x2) / 2, (hit.n.y1 + hit.n.y2) / 2);
    return true;
  }

  /** Poll the UI until a text appears (or timeout). Returns nodes or null. */
  async waitText(what, { timeout = 60000, exact = false, interval = 4000 } = {}) {
    const t0 = Date.now();
    while (Date.now() - t0 < timeout) {
      const nodes = await this.uiNodes({ timeout: 30000 });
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
    const out = await this.term(`${cmd} && echo ZZOKZZ || echo ZZFAILZZ`, { timeout, quiet: true, tries: 2 });
    return { ok: ocrHas(out, 'ZZOKZZ'), out };
  }

  async logcrashes() {
    return this.term('logcat -d -b crash 2>/dev/null | tail -n 80', { timeout: 45000, quiet: true });
  }

  async close() {
    try { await this.browser.close(); } catch {}
    this.report.finishedAt = new Date().toISOString();
    fs.writeFileSync(path.join(this.out, 'report.json'), JSON.stringify(this.report, null, 2));
  }
}

/** Build a fuzzy regex for an OCR-expected literal (digit/letter confusions, optional spaces). */
function fuzzyRe(s) {
  const fuzzy = {
    0: '[0OoQ]', 1: '[1lI|]', 2: '[2Zz]', 3: '[3]', 4: '[4]', 5: '[5Ss]', 6: '[6G]', 7: '[7]', 8: '[8B]', 9: '[9]',
    R: '[Rr]', K: '[Kk]', Z: '[Zz2]', O: '[Oo0]',
  };
  const parts = String(s).split('').map((ch) => {
    if (ch === ' ') return '\\s*';
    if (/[a-z0-9]/i.test(ch)) {
      const up = ch.toUpperCase();
      return fuzzy[up] ?? ch;
    }
    return ch.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  });
  return new RegExp(parts.join('\\s*'), 'g');
}

function ocrHas(text, marker) {
  return fuzzyRe(marker).test(String(text));
}

function logLine(outDir, file, line) {
  fs.appendFileSync(path.join(outDir, file), `${line}\n`);
}

function unescapeXml(s) {
  return s.replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
}

export { sleep };
