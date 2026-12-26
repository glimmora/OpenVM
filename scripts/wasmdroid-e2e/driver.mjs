// SPDX-License-Identifier: MIT
// Wasmdroid E2E driver: drives the local wasmdroid page (http://127.0.0.1:8497)
// with Playwright — boots the Android phone, installs an APK, taps the screen
// through the root terminal (`input tap`), and reads short command results by
// OCR of the terminal panel (wterm paints output onto a canvas: no DOM text).
//
// Terminal contract (lessons from runs 2–5):
//  - Key EVENTS reach the wterm (Ctrl+C visibly lands); text inserted as key
//    events via keyboard.type works (run 2). CDP insertText does NOT.
//  - wterm's hidden textarea must not be .focus()-ed from JS (steals focus
//    and kills typing); a real click on the console rows focuses it.
//  - Output is canvas-rendered: read it by OCR over the whole right panel.
//  - Keep every command's output SHORT (one or two lines): do the parsing on
//    the phone (grep) instead of streaming long output through the console.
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

  async shot(name, clip = undefined) {
    this.shotNo += 1;
    const file = `${String(this.shotNo).padStart(3, '0')}-${name}.png`;
    try {
      await this.page.screenshot({ path: path.join(this.out, file), timeout: 20000, ...(clip ? { clip } : {}) });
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
    if (s.rowsVisible) return;
    for (let i = 0; i < 480 && !s.btnVisible; i++) { // up to 40 min while booting
      await sleep(5000);
      s = await state();
      if (s.rowsVisible) return;
    }
    await this.page.click('#row-term', { timeout: 10000 });
    for (let i = 0; i < 10; i++) {
      await sleep(500);
      s = await state();
      if (s.rowsVisible) break;
    }
  }

  /** Focus the terminal: real click on the console rows (JS .focus() on the
   *  hidden textarea steals focus and kills typing — never do that). */
  async focusTerminal() {
    try {
      const row = this.page.locator('.term-row').first();
      if (await row.count()) {
        await row.click({ timeout: 3000, force: true });
        return;
      }
    } catch { /* fall through */ }
    await this.page.mouse.click(960, 900);
  }

  /** OCR the whole right-hand panel area — whatever console text is visible. */
  async termRead() {
    const file = path.join(this.out, '_term.png');
    await this.page.screenshot({ path: file, clip: { x: 620, y: 0, width: 1300, height: 1080 }, timeout: 15000 });
    try {
      const { stdout } = await execFileP('tesseract', [file, 'stdout', '--psm', '6'], { timeout: 25000 });
      return stdout;
    } catch {
      return '';
    }
  }

  /** Type a command, wait for its marker, return the OCR'd output (short!). */
  async term(cmd, { timeout = 60000, tries = 2 } = {}) {
    await this.openTerminal();
    for (let attempt = 0; attempt < Math.max(1, tries); attempt++) {
      const seq = ++this.termSeq;
      const marker = `RR${seq}KK`;
      await this.focusTerminal();
      await this.page.keyboard.press('Control+c');
      await this.page.keyboard.press('Enter');
      await sleep(350);
      await this.page.keyboard.type(cmd, { delay: 18 });
      await this.page.keyboard.type(`;echo ${marker}`, { delay: 18 });
      await this.page.keyboard.press('Enter');
      const t0 = Date.now();
      let text = '';
      while (Date.now() - t0 < timeout) {
        text = await this.termRead().catch(() => '');
        const hits = [...text.matchAll(fuzzyRe(marker))];
        if (hits.length) {
          let out = text.slice(0, hits[hits.length - 1].index);
          const echo = cmd.slice(0, Math.min(24, cmd.length)).toLowerCase();
          const at = out.toLowerCase().lastIndexOf(echo);
          if (at >= 0) out = out.slice(at + echo.length);
          out = out.replace(/root@wasmdroid:[^\n]*/g, '').replace(/[#|]\s*$/gm, '').trim();
          return out;
        }
        await sleep(900);
      }
      logLine(this.out, 'term.log', `[attempt ${attempt + 1}] marker ${marker} not seen for: ${cmd}\n--- OCR ---\n${text.slice(0, 1800)}`);
    }
    throw new Error(`terminal command timed out: ${cmd.slice(0, 80)}`);
  }

  // ---------------------------------------------------------- phone input ---
  async tap(x, y) {
    return this.term(`input tap ${Math.round(x)} ${Math.round(y)}`, { timeout: 20000, tries: 1 }).catch((e) => {
      logLine(this.out, 'term.log', `tap failed: ${e.message}`);
    });
  }

  async inputText(text) {
    return this.term(`input text '${String(text).replace(/ /g, '%s')}'`, { timeout: 20000, tries: 1 });
  }

  async keyevent(code) {
    return this.term(`input keyevent ${code}`, { timeout: 20000, tries: 1 });
  }

  // -------------------------------------------------------- UI via device ---
  /** Dump the UI and ask the phone for ONE fact: does the text exist? */
  async hasText(what, { exact = true } = {}) {
    const q = exact ? `text="${what}"` : what;
    const out = await this.term(
      `uiautomator dump /sdcard/uidump.xml >/dev/null 2>&1; grep -c '${shellEsc(q)}' /sdcard/uidump.xml`,
      { timeout: 45000 },
    ).catch(() => '');
    const m = out.match(/\d+/);
    return m ? Number(m[0]) > 0 : false;
  }

  /** Get the bounds of the node whose text (or content-desc) matches. Returns [x1,y1,x2,y2]. */
  async findBounds(what, { attr = 'text' } = {}) {
    const out = await this.term(
      `uiautomator dump /sdcard/uidump.xml >/dev/null 2>&1; grep -oE '${attr}="${shellEsc(what)}"[^/>]*bounds="\\[[0-9]+,[0-9]+\\]\\[[0-9]+,[0-9]+\\]"' /sdcard/uidump.xml | head -1`,
      { timeout: 45000 },
    ).catch(() => '');
    const m = out.match(/\[(\d+),(\d+)\]\[(\d+),(\d+)\]/);
    if (!m) return null;
    return [Number(m[1]), Number(m[2]), Number(m[3]), Number(m[4])];
  }

  /** All EditText field bounds on screen, ordered by y (top to bottom). */
  async findEditTexts() {
    const out = await this.term(
      `uiautomator dump /sdcard/uidump.xml >/dev/null 2>&1; grep -oE 'class="[^"]*EditText"[^/>]*bounds="\\[[0-9]+,[0-9]+\\]\\[[0-9]+,[0-9]+\\]"' /sdcard/uidump.xml`,
      { timeout: 45000 },
    ).catch(() => '');
    const re = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/g;
    const list = [];
    let m;
    while ((m = re.exec(out))) list.push([+m[1], +m[2], +m[3], +m[4]]);
    return list.sort((a, b) => a[1] - b[1]);
  }

  /** Tap the center of the node with this text. */
  async tapText(what, { attr = 'text', tries = 2 } = {}) {
    for (let i = 0; i < Math.max(1, tries); i++) {
      const b = await this.findBounds(what, { attr });
      if (b) {
        await this.tap((b[0] + b[2]) / 2, (b[1] + b[3]) / 2);
        return true;
      }
    }
    return false;
  }

  /** Poll until a UI text appears. */
  async waitText(what, { timeout = 90000, exact = true, interval = 6000 } = {}) {
    const t0 = Date.now();
    while (Date.now() - t0 < timeout) {
      if (await this.hasText(what, { exact }).catch(() => false)) return true;
      await sleep(interval);
    }
    return false;
  }

  /** All visible texts (compact, device-side formatted) — for debugging. */
  async uiSummary() {
    const out = await this.term(
      `uiautomator dump /sdcard/uidump.xml >/dev/null 2>&1; grep -oE 'text="[^"]{1,40}"|content-desc="[^"]{1,40}"' /sdcard/uidump.xml | head -40 | tr '\\n' '~'`,
      { timeout: 45000 },
    ).catch(() => '');
    return out.split(/[~\n]/).map((s) => s.replace(/^text=|^content-desc=/, '').replace(/"/g, '')).filter(Boolean);
  }

  // ------------------------------------------------------------- shell io ---
  async shellOK(cmd, { timeout = 30000 } = {}) {
    const out = await this.term(`${cmd} && echo ZZOKZZ || echo ZZFAILZZ`, { timeout }).catch(() => '');
    return { ok: fuzzyRe('ZZOKZZ').test(out), out };
  }

  async crashLineCount() {
    const out = await this.term('logcat -d -b crash 2>/dev/null | wc -l', { timeout: 45000 }).catch(() => '?');
    const m = String(out).match(/\d+/);
    return m ? Number(m[0]) : -1;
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

function shellEsc(s) {
  return String(s).replace(/'/g, "'\\''");
}

function logLine(outDir, file, line) {
  fs.appendFileSync(path.join(outDir, file), `${line}\n`);
}

export { sleep };
