// SPDX-License-Identifier: MIT
// Wasmdroid E2E driver: drives the local wasmdroid page (http://127.0.0.1:8497)
// with Playwright — boots the Android phone, installs an APK, taps the screen
// through the root terminal (`input tap`), and reads short command results by
// OCR of the terminal panel (wterm paints output onto a canvas: no DOM text).
//
// Terminal contract (lessons from runs 2–6):
//  - Text must be typed as KEY EVENTS (keyboard.type). CDP insertText does
//    nothing; JS .focus() on the hidden textarea steals focus and kills typing.
//  - Typing can drop characters: every command's ECHO IS VERIFIED by OCR
//    before Enter is pressed; a garbled line is retyped, never run.
//  - Answers are word-marked (YYYESYY/YYNOYY) — never bare digits, which OCR
//    confuses with stale console history.
//  - uiautomator dump is flaky on busy screens: rm + retry before every read.
import { chromium } from 'playwright';
import fs from 'node:fs';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const SITE = process.env.WASMDROID_URL || 'http://127.0.0.1:8497/';
const SERVER_LOG = new URL('__log', SITE).href;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const execFileP = promisify(execFile);
// Word markers OCR far better than digit strings (tesseract knows words).
const WORDS = ['MANGO', 'PEACH', 'GRAPE', 'BERRY', 'LEMON', 'OLIVE', 'MELON', 'QUARK', 'WALNUT', 'CEDAR', 'MAPLE', 'BIRCH', 'CORAL', 'DELTA', 'FABLE', 'GHOST', 'TIGER', 'VIPER', 'ZEBRA', 'YACHT', 'ANCHOR', 'BEACON', 'CARGO', 'DINGO'];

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
        '--force-device-scale-factor=2', // crisp 2x console text for OCR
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
      const opts = { path: path.join(this.out, file), timeout: 20000 };
      if (clip) opts.clip = clip;
      await this.page.screenshot(opts);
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

  /** Focus the terminal: a real click on the console rows. */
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

  /** Keep the phone awake, disable the lock screen, set the dump path var. */
  async setupShell() {
    await this.term('svc power stayon true', { timeout: 30000 }).catch(() => {});
    await this.term('locksettings set-disabled true', { timeout: 30000 }).catch(() => {});
    await this.keyevent(224).catch(() => {});
    await this.term('wm dismiss-keyguard', { timeout: 30000 }).catch(() => {});
  }

  /** OCR the console text block: the union of the visible .term-row rects —
   *  the console sits at the TOP during boot and grows downward when busy. */
  async termRead() {
    const clip = await this.page.evaluate(() => {
      const rows = Array.from(document.querySelectorAll('.term-row'));
      if (!rows.length) return null;
      let x1 = Infinity, y1 = Infinity, x2 = -Infinity, y2 = -Infinity;
      for (const r of rows) {
        const b = r.getBoundingClientRect();
        if (b.width === 0 && b.height === 0) continue;
        x1 = Math.min(x1, b.x); y1 = Math.min(y1, b.y);
        x2 = Math.max(x2, b.x + b.width); y2 = Math.max(y2, b.y + b.height);
      }
      if (x2 < 0) return null;
      return { x: Math.max(0, x1 - 12), y: Math.max(0, y1 - 12), width: Math.min(1920, x2 - x1 + 24), height: Math.min(1080, y2 - y1 + 24) };
    }).catch(() => null);
    const c = clip && clip.width > 50 && clip.height > 40
      ? clip
      : { x: 1015, y: 0, width: 905, height: 1080 };
    const file = path.join(this.out, '_term.png');
    try {
      await this.page.screenshot({ path: file, clip: c, timeout: 15000 });
    } catch {
      return '';
    }
    try {
      const { stdout } = await execFileP('tesseract', [file, 'stdout', '--psm', '6'], { timeout: 60000 });
      return stdout;
    } catch {
      return '';
    }
  }

  /** Type a command, verify its echo, then run it and read the (short) output.
   *  NEVER send Ctrl+C: a SIGINT during shell init kills the root shell
   *  ("The shell was killed by signal 2") and the panel waits for a manual
   *  "New shell" click. Leftover partial lines are flushed with a bare Enter. */
  async term(cmd, { timeout = 60000, tries = 2 } = {}) {
    await this.openTerminal();
    const maxAttempts = Math.max(1, tries) + 1;
    for (let attempt = 0; attempt < maxAttempts; attempt++) {
      const seq = ++this.termSeq;
      // Unique two-word marker: the echo line contains it once, the command's
      // output prints it once — completion = 2 hits (echo + output).
      const marker = `${WORDS[seq % WORDS.length]}-${WORDS[Math.floor(seq / WORDS.length) % WORDS.length]}`;
      // `clear` first: the console then holds only this command's echo and
      // output — no stale markers from previous commands to pollute matching.
      const full = `clear; ${cmd};echo ${marker}`;
      if (attempt > 0) {
        // Recover if a previous attempt killed the shell.
        const t = await this.termRead().catch(() => '');
        if (/signal|New shell/i.test(t)) {
          try {
            await this.page.getByText('New shell', { exact: false }).click({ timeout: 4000 });
            await sleep(7000);
          } catch { /* button not found — continue */ }
        }
      }
      await this.focusTerminal();
      await this.page.keyboard.press('Enter');
      await sleep(350);
      await this.page.keyboard.type(full, { delay: 18 });
      await sleep(800);
      // Verify the typed line echoed (head or tail slice — wrapping tolerant).
      const pending = await this.termRead().catch(() => '');
      const echoOk = fuzzyHas(pending, cmd.slice(-12)) || fuzzyHas(pending, cmd.slice(0, 12));
      if (!echoOk && attempt < maxAttempts - 1) {
        logLine(this.out, 'term.log', `[retype ${attempt + 1}] echo garbled for: ${cmd}\n--- OCR ---\n${pending.slice(0, 900)}`);
        continue;
      }
      await this.page.keyboard.press('Enter');
      const t0 = Date.now();
      let text = '';
      while (Date.now() - t0 < timeout) {
        text = await this.termRead().catch(() => '');
        const hits = [...text.matchAll(fuzzyRe(marker))];
        if (hits.length >= 2) {
          // Echo survived (clear unsupported): [prompt][echo…MARK][output][MARK].
          let out = text.slice(0, hits[hits.length - 1].index);
          out = out.slice(hits[0].index + hits[0].length);
          return out.trim();
        }
        if (hits.length === 1) {
          // clear wiped the typed echo: the single marker is the OUTPUT's, and
          // everything above it (minus echo/prompt remnants) is the output.
          let out = text.slice(0, hits[0].index);
          const echoAt = fuzzyLastIndex(out, cmd);
          if (echoAt >= 0) out = out.slice(echoAt + cmd.length);
          out = out.replace(/root@wasmdroid:[^\n]*/g, '').replace(/clear;?\s*/g, '');
          return out.trim();
        }
        await sleep(900);
      }
      logLine(this.out, 'term.log', `[attempt ${attempt + 1}] marker ${marker} not seen for: ${cmd}\n--- OCR ---\n${text.slice(0, 1800)}`);
    }
    throw new Error(`terminal command failed: ${cmd.slice(0, 80)}`);
  }

  // ---------------------------------------------------------- phone input ---
  async tap(x, y) {
    return this.term(`input tap ${Math.round(x)} ${Math.round(y)}`, { timeout: 25000, tries: 1 }).catch((e) => {
      logLine(this.out, 'term.log', `tap failed: ${e.message}`);
    });
  }

  async inputText(text) {
    return this.term(`input text '${String(text).replace(/ /g, '%s')}'`, { timeout: 25000, tries: 1 });
  }

  async keyevent(code) {
    return this.term(`input keyevent ${code}`, { timeout: 25000, tries: 1 });
  }

  // -------------------------------------------------------- UI via device ---
  /** Does the UI contain this text? Word-marked answer — immune to digit noise. */
  async hasText(what, { exact = true } = {}) {
    const q = exact ? `text="${what}"` : what;
    const out = await this.term(
      `rm -f /sdcard/u; uiautomator dump /sdcard/u >/dev/null 2>&1; grep -q '${shellEsc(q)}' /sdcard/u 2>/dev/null && echo YYYESYY || echo YYNOYY`,
      { timeout: 60000 },
    ).catch(() => '');
    return fuzzyHas(out, 'YYYESYY');
  }

  /** Bounds of the node whose text (or content-desc) matches: [x1,y1,x2,y2].
   *  Only nodes with plausible on-screen bounds are returned — the semantics
   *  tree also contains invisible nodes at [0,0][0,0]. */
  async findBounds(what, { attr = 'text', contains = false } = {}) {
    const pat = contains
      ? `${attr}="[^"]*${xmlEsc(what)}[^"]*"[^>]*bounds="\\[[0-9]+,[0-9]+\\]\\[[0-9]+,[0-9]+\\]"`
      : `${attr}="${xmlEsc(what)}"[^>]*bounds="\\[[0-9]+,[0-9]+\\]\\[[0-9]+,[0-9]+\\]"`;
    const out = await this.term(
      `rm -f /sdcard/u; uiautomator dump /sdcard/u >/dev/null 2>&1; grep -oE '${pat}' /sdcard/u 2>/dev/null | head -4`,
      { timeout: 60000 },
    ).catch(() => '');
    const re = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/g;
    let m;
    while ((m = re.exec(out))) {
      const [x1, y1, x2, y2] = [+m[1], +m[2], +m[3], +m[4]];
      if (x2 > x1 + 10 && y2 > y1 + 10 && x1 >= 0 && y1 >= 0 && x2 <= 1080 && y2 <= 1920) {
        return [x1, y1, x2, y2];
      }
    }
    // Diagnostic: what does the raw node actually look like?
    if (!out.trim()) {
      const raw = await this.term(
        `grep -oE '<node[^>]*${attr}="[^"]*${xmlEsc(what)}[^"]*"[^>]*>' /sdcard/u 2>/dev/null | head -2`,
        { timeout: 45000 },
      ).catch(() => '');
      logLine(this.out, 'term.log', `[findBounds-miss] ${what}: raw node: ${raw.slice(0, 400) || '(nothing — text absent from dump)'}`);
    } else {
      logLine(this.out, 'term.log', `[findBounds-miss] ${what}: matched but bounds rejected: ${out.slice(0, 300)}`);
    }
    return null;
  }

  /** All EditText field bounds on screen, ordered by y (top to bottom). */
  async findEditTexts() {
    const out = await this.term(
      `rm -f /sdcard/u; uiautomator dump /sdcard/u >/dev/null 2>&1; grep -oE 'class="[^"]*EditText"[^>]*bounds="\\[[0-9]+,[0-9]+\\]\\[[0-9]+,[0-9]+\\]"' /sdcard/u 2>/dev/null`,
      { timeout: 60000 },
    ).catch(() => '');
    const re = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/g;
    const list = [];
    let m;
    while ((m = re.exec(out))) list.push([+m[1], +m[2], +m[3], +m[4]]);
    return list.sort((a, b) => a[1] - b[1]);
  }

  /** Tap the center of the node with this text (exact or contains). */
  async tapText(what, { attr = 'text', tries = 2, contains = false } = {}) {
    for (let i = 0; i < Math.max(1, tries); i++) {
      const b = await this.findBounds(what, { attr, contains });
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
      `rm -f /sdcard/u; uiautomator dump /sdcard/u >/dev/null 2>&1; grep -oE 'text="[^"]{1,40}"|content-desc="[^"]{1,40}"' /sdcard/u 2>/dev/null | head -40 | tr '\\n' '~'`,
      { timeout: 60000 },
    ).catch(() => '');
    return out.split(/[~\n]/).map((s) => s.replace(/^text=|^content-desc=/, '').replace(/"/g, '')).filter(Boolean);
  }

  /** What window is focused right now? */
  async currentFocus() {
    return this.term('dumpsys window 2>/dev/null | grep -m1 mCurrentFocus', { timeout: 45000 }).catch(() => '');
  }

  // ------------------------------------------------------------- shell io ---
  async shellOK(cmd, { timeout = 30000 } = {}) {
    const out = await this.term(`${cmd} && echo ZZOKZZ || echo ZZFAILZZ`, { timeout }).catch(() => '');
    return { ok: fuzzyHas(out, 'ZZOKZZ'), out };
  }

  async crashLineCount() {
    const out = await this.term('logcat -d -b crash 2>/dev/null | grep -c .', { timeout: 45000 }).catch(() => '');
    return out;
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
    R: '[Rr]', K: '[Kk]', Z: '[Zz2]', O: '[Oo0]', Y: '[Yy]', E: '[Ee]', S: '[Ss5]', N: '[Nn]',
  };
  const parts = String(s).split('').map((ch) => {
    if (ch === ' ') return '\\s*';
    if (/[a-z0-9]/i.test(ch)) {
      const up = ch.toUpperCase();
      return fuzzy[up] ?? ch;
    }
    return ch.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  });
  return new RegExp(parts.join('\\s*'), 'gi');
}

function fuzzyHas(text, literal) {
  return fuzzyRe(literal).test(String(text));
}

/** Last fuzzy-occurrence index of `literal` in `text` (for output extraction). */
function fuzzyLastIndex(text, literal) {
  const hits = [...String(text).matchAll(fuzzyRe(literal))];
  return hits.length ? hits[hits.length - 1].index : -1;
}

function shellEsc(s) {
  return String(s).replace(/'/g, "'\\''");
}

/** Escape a literal for grepping inside uiautomator's XML (e.g. & → &amp;). */
function xmlEsc(s) {
  return shellEsc(String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;'));
}

function logLine(outDir, file, line) {
  fs.appendFileSync(path.join(outDir, file), `${line}\n`);
}

export { sleep };
