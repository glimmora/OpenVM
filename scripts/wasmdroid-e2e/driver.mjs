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
// Hardened uiautomator dump loop — INLINE FALLBACK only, used when the
// pushed oq.sh helper is unavailable. Typed lines garble above ~200 chars
// (observed runs 34–36: spaces drop, shell shows a `>` continuation prompt),
// so every UI query normally goes through the pushed helper instead.
const UIDUMP = "pkill -f uiautomator 2>/dev/null; rm -f /data/local/tmp/u; for i in 1 2 3; do timeout 8 uiautomator dump /data/local/tmp/u >/dev/null 2>&1; [ -f /data/local/tmp/u ] && break; sleep 1; done";

// oq.sh — device-side UI-query helper, PUSHED to /sdcard/Download (never
// typed). Short typed invocations: `sh oq.sh q 'needle'`, `sh oq.sh S`, …
// The dump loop pkills stale uiautomator helpers and retries 5x: a fresh
// install can wedge uiautomator for minutes while the UI is fully rendered.
const OQ_SCRIPT = `#!/system/bin/sh
# oq.sh — OpenVM E2E UI-query helper (PUSHED, never typed: typed lines garble).
# Modes (needle is built DEVICE-SIDE from raw text — typed commands carry no
# double quotes; typing drops them, observed runs 34-37):
#   t  <text>  -> YYYESYY/YYNOYY   exact text= match
#   s  <text>  -> YYYESYY/YYNOYY   substring match (text= or content-desc=)
#   bt <text>  -> bounds coords    exact text (strategy A, then B fallback)
#   bc <text>  -> bounds coords    contains text (A, then B)
#   S          -> visible texts summary
#   E          -> EditText bounds
# Scratch dir: run 56 proved BOTH hardcoded candidates can be unwritable for
# the wterm shell user (u0_a82): /data/local/tmp is root:shell rw (probe fails)
# and /sdcard/Download turned read-only FUSE ("can't create .../e: Read-only
# file system" x3 -> DUMPFAIL on every query, whole run fell back to OCR).
# Run 58: probing with a HIDDEN filename is useless on FUSE /sdcard (dotfiles
# rejected). Run 59: the 'touch' binary appears unavailable in the wterm
# shell — every probe failed even though runs 34-55 happily wrote dumps to
# /data/local/tmp via plain shell redirection. Probe with PURE REDIRECTION
# (no external binary), keep a visible filename, and when nothing works say
# WHY (uid/HOME/PWD) in the DUMPFAIL line so the next run is diagnosable.
D=
for _c in "$TMPDIR" "$PWD" "$HOME" /data/local/tmp /sdcard/Download /sdcard; do
  [ -n "$_c" ] || continue
  if ( echo ok > "$_c/oqprobe.tmp" ) 2>/dev/null; then D="$_c"; break; fi
done
for _c in "$TMPDIR" "$PWD" "$HOME" /data/local/tmp /sdcard/Download /sdcard; do
  [ -n "$_c" ] && rm -f "$_c/oqprobe.tmp" 2>/dev/null
done
if [ -z "$D" ]; then
  echo "DUMPFAIL:no-writable-scratch(uid=$(id 2>/dev/null),HOME=$HOME,PWD=$PWD,TMPDIR=$TMPDIR)"
  exit 0
fi
U="$D/u"
E="$D/e"
DUMP() {
  pkill -f uiautomator 2>/dev/null
  rm -f "$U" "$E"
  i=0
  while [ "$i" -lt 3 ]; do
    timeout 8 uiautomator dump "$U" >/dev/null 2>"$E"
    [ -f "$U" ] && return 0
    sleep 1
    i=$((i+1))
  done
  echo DUMPFAIL:$(tail -1 "$E" 2>/dev/null)
  return 1
}
COORDS='\\[[0-9]*,[0-9]*\\]\\[[0-9]*,[0-9]*\\]'
BND='bounds="'
case "$1" in
  t) DUMP || { echo YYNOYY; exit 0; }
     grep -q 'text="'"$2"'"' "$U" 2>/dev/null && echo YYYESYY || echo YYNOYY ;;
  s) DUMP || { echo YYNOYY; exit 0; }
     grep -q "$2" "$U" 2>/dev/null && echo YYYESYY || echo YYNOYY ;;
  bt|bc)
     DUMP || exit 0
     if [ "$1" = bt ]; then N='text="'"$2"'"'; else N='text=.[^"]*'"$2"'[^"]*.'; fi
     o=$(grep -oE "$N"'[^>]*'"$BND""$COORDS"'"' "$U" 2>/dev/null)
     [ -n "$o" ] || o=$(sed 's#><#>\\n<#g' "$U" | grep "$N" | grep -o "$BND""$COORDS"'"' | tail -4)
     printf '%s\\n' "$o" | grep -o "$COORDS" | tail -4 ;;
  S) DUMP || exit 0
     sed 's#><#>\\n<#g' "$U" | grep -o 'text="[^"]*"\\|content-desc="[^"]*"' | head -40 | tr '\\n' '~' ;;
  E) DUMP || exit 0
     sed 's#><#>\\n<#g' "$U" | grep EditText | grep -o "$BND""$COORDS"'"' | head -6 ;;
esac
`;
// Word markers OCR far better than digit strings (tesseract knows words).
const WORDS = ['MANGO', 'PEACH', 'GRAPE', 'BERRY', 'LEMON', 'OLIVE', 'MELON', 'QUARK', 'WALNUT', 'CEDAR', 'MAPLE', 'BIRCH', 'CORAL', 'DELTA', 'FABLE', 'GHOST', 'TIGER', 'VIPER', 'ZEBRA', 'YACHT', 'ANCHOR', 'BEACON', 'CARGO', 'DINGO'];

export class Phone {
  constructor(page, outDir) {
    this.page = page;
    this.out = outDir;
    this.shotNo = 0;
    this.termSeq = 0;
    /** Device path of the pushed oq.sh helper (null until pushed). */
    this.oq = null;
    /** Cached #fb canvas rect + intrinsic size (page->phone mapping). */
    this._fbBox = null;
    this.report = { steps: [], startedAt: new Date().toISOString() };
  }

  /** Push the oq.sh UI-query helper via the page's "Add files" input.
   *  Typed lines garble above ~200 chars (dropped spaces → shell `>` prompt),
   *  so every UI query becomes a ~25-char `sh oq.sh …` invocation instead.
   *  Returns true when the helper is live; callers fall back to inline
   *  commands otherwise. */
  async pushQueryHelper() {
    const local = path.join(this.out, 'oq.sh');
    fs.writeFileSync(local, OQ_SCRIPT);
    try { await this.page.setInputFiles('#filesinput', local); } catch { /* files panel may be closed */ }
    for (let i = 0; i < 8; i++) {
      await sleep(4000);
      const r = await this.shellOK('[ -f /sdcard/Download/oq.sh ]', { timeout: 45000 }).catch(() => ({ ok: false }));
      if (r.ok) { this.oq = '/sdcard/Download/oq.sh'; return true; }
    }
    return false;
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

  /** Keep the phone awake, disable the lock screen, kill all animations
   *  (uiautomator dump waits for an idle UI — animated screens never dump). */
  async setupShell() {
    await this.term('svc power stayon true', { timeout: 30000 }).catch(() => {});
    await this.term('locksettings set-disabled true', { timeout: 30000 }).catch(() => {});
    await this.term('settings put global window_animation_scale 0', { timeout: 30000 }).catch(() => {});
    await this.term('settings put global transition_animation_scale 0', { timeout: 30000 }).catch(() => {});
    await this.term('settings put global animator_duration_scale 0', { timeout: 30000 }).catch(() => {});
    await this.keyevent(224).catch(() => {});
    await this.term('wm dismiss-keyguard', { timeout: 30000 }).catch(() => {});
  }

  /** Read the terminal — PRIMARY SOURCE: a direct snapshot of the wterm core
   *  (globalThis.__wterm.bridge, exposed by the debug patch). The announcements
   *  DOM channel is focus-sensitive, pause-prone and loses history on
   *  invalidation (runs 13-15); the bridge always reflects the live screen +
   *  scrollback. Mirrors wterm's own snapshot() logic (scrollback index is
   *  core.getScrollbackCount() - absolute - 1). */
  async termRead() {
    const snap = await this.page.evaluate(() => {
      const w = globalThis.__wterm;
      const c = w && w.bridge;
      if (!c || typeof c.getCols !== 'function') return '';
      try {
        const cols = c.getCols();
        const rows = c.getRows();
        const o = (c.getScrollbackCount ? c.getScrollbackCount() : 0) || 0;
        const disc = (c.getScrollbackDiscardedCount ? c.getScrollbackDiscardedCount() : 0) || 0;
        const from = Math.max(0, o - 30);
        const lines = [];
        for (let t = from; t < o + rows; t++) {
          let line = '';
          if (t < o) {
            const r = o - t - 1;
            const len = c.getScrollbackLineLen ? c.getScrollbackLineLen(r) : 0;
            for (let x = 0; x < len; x++) {
              const cell = c.getScrollbackCell(r, x);
              if (!cell || cell.width === 0 || cell.spacerHead) continue;
              line += cell.chars ?? String.fromCodePoint(cell.char || 32);
            }
          } else {
            const row = t - o;
            for (let x = 0; x < cols; x++) {
              const cell = c.getCell(row, x);
              if (!cell || cell.width === 0 || cell.spacerHead) continue;
              line += cell.chars ?? String.fromCodePoint(cell.char || 32);
            }
          }
          lines.push(line.replace(/\s+$/, ''));
        }
        return `\n${lines.join('\n')}\n`;
      } catch (e) { return ''; }
    }).catch(() => '');
    if (snap.trim()) return snap;
    // Fallback 1: the patched announcements DOM.
    const dom = await this.page.evaluate(() => {
      const live = document.querySelector('.term-announcements');
      if (!live || !live.children.length) return '';
      return Array.from(live.children).map((c) => c.textContent).join('\n');
    }).catch(() => '');
    if (dom.trim()) return dom;
    // Fallback 2: OCR of the console region.
    return this.termReadOcr();
  }

  /** OCR fallback: the union of the visible .term-row rects. */
  async termReadOcr() {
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

  /** Type a command and read its output. The patched wterm gives us EXACT
   *  rendered text (.term-announcements). The typed line echoes ";echo MARKER";
   *  the shell then prints the output followed by a standalone "MARKER" line —
   *  so completion = 2 occurrences, and the output is what lies between them. */
  async term(cmd, { timeout = 60000, tries = 3 } = {}) {
    await this.openTerminal();
    const maxAttempts = Math.max(1, tries) + 1;
    for (let attempt = 0; attempt < maxAttempts; attempt++) {
      const seq = ++this.termSeq;
      const marker = `${WORDS[seq % WORDS.length]}-${WORDS[Math.floor(seq / WORDS.length) % WORDS.length]}`;
      const full = `${cmd};echo ${marker}`;
      if (attempt > 0) {
        const t = await this.termRead().catch(() => '');
        if (/signal|New shell/i.test(t)) {
          try {
            await this.page.getByText('New shell', { exact: false }).click({ timeout: 4000 });
            await sleep(7000);
          } catch { /* button not found */ }
        }
      }
      await this.focusTerminal();
      await this.page.keyboard.press('Enter'); // flush any pending junk
      await sleep(350);
      // 40 ms/char: 16 ms dropped spaces, quotes and whole chunks under
      // load (runs 34-37) — the retype loop then ran garbled final attempts.
      await this.page.keyboard.type(full, { delay: 40 });
      await sleep(600);
      // EXACT typing check: the pending console line must end with the marker
      // (a wrapped line may end with the marker's tail — accept both).
      const rawPending = await this.termRead().catch(() => '');
      // The announcements publish EVERY render of the pending line — the LAST
      // non-empty chunk is its final wrap segment, a suffix of the full line.
      const chunks = rawPending.split('\n').filter((l) => l.replace(/<+\s*$/, '').trim());
      // Strip the shell prompt prefix: a SHORT line renders as ONE chunk that
      // still carries "root@wasmdroid:/# " — without this strip the echo of a
      // PERFECTLY typed short line never matched expected and every command
      // was retyped into oblivion (runs 34-38: "echo BOOTPROBE" mismatched
      // 3x per attempt while EXPECT and LAST CHUNK were identical modulo the
      // prompt). Also strip a `> ` continuation prompt the same way.
      const last = ((chunks[chunks.length - 1] || ''))
        .replace(/<+\s*$/, '')
        .replace(/^[^@\n]*@[^:\n]*:[^#\n]*[#$]\s?/, '')
        .replace(/^>\s?/, '')
        .replace(/\s+/g, '');
      const expected = full.replace(/\s+/g, '');
      const ok = last.length > 12 && (expected.endsWith(last) || last === expected || expected.includes(last));
      if (!ok) {
        logLine(this.out, 'term.log', `[retype ${attempt + 1}] typed line mismatch for: ${cmd}\n--- EXPECT(tail) ---\n${expected.slice(-70)}\n--- LAST CHUNK ---\n${last.slice(-90)}`);
        if (attempt < maxAttempts - 1) continue;
        // Never EXECUTE a garbled line: a wrong command is worse than a
        // failed one (mis-taps, half-typed pipelines wedging the shell).
        logLine(this.out, 'term.log', `[giveup] typing never verified for: ${cmd}`);
        throw new Error(`typing never verified: ${cmd.slice(0, 60)}`);
      }
      await this.page.keyboard.press('Enter');
      const markerRe = marker.split('').map((c) => c.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('\\s*');
      const t0 = Date.now();
      let text = '';
      while (Date.now() - t0 < timeout) {
        text = await this.termRead().catch(() => '');
        const hits = [...text.matchAll(new RegExp(markerRe, 'g'))];
        const echoHits = hits.filter((h) => /;echo\s*$/.test(text.slice(Math.max(0, h.index - 6), h.index)));
        const outputHits = hits.filter((h) => !echoHits.includes(h));
        if (outputHits.length) {
          // Output lies between the echo's marker (or the last prompt) and the
          // standalone output marker.
          let out;
          if (echoHits.length) {
            const e = echoHits[echoHits.length - 1];
            out = text.slice(e.index + e[0].length, outputHits[outputHits.length - 1].index);
          } else {
            out = text.slice(0, outputHits[outputHits.length - 1].index);
          }
          out = out.split('\n')
            .filter((l) => !/[wW]a[sS]mdr[o0]id[^]{0,25}#/.test(l))
            .filter((l) => !/^\s*$/.test(l))
            .join('\n');
          return out.trim();
        }
        await sleep(700);
      }
      logLine(this.out, 'term.log', `[attempt ${attempt + 1}] marker ${marker} not seen for: ${cmd}\n--- TEXT ---\n${text.slice(0, 1500)}`);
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
    const out = this.oq
      ? await this.term(`sh ${this.oq} ${exact ? 't' : 's'} '${shellEsc(what)}'`, { timeout: 60000 }).catch(() => '')
      : await this.term(
          `${UIDUMP}; grep -q '${shellEsc(q)}' /data/local/tmp/u 2>/dev/null && echo YYYESYY || echo YYNOYY`,
          { timeout: 60000 },
        ).catch(() => '');
    if (fuzzyHas(out, 'YYYESYY')) return true;
    // Dump engine broken (uiautomator hang/idle failure) — fall back to OCR
    // of the phone canvas: independent of the accessibility pipeline.
    if (/DUMPFAIL/.test(out)) return this.hasTextOcr(what);
    return false;
  }

  /** OCR of the phone-canvas (left) region — independent of uiautomator. */
  /** The phone framebuffer canvas (#fb): page rect + intrinsic (phone)
   *  resolution — OCR coordinates transform from page to phone pixels. */
  async phoneCanvasBox() {
    if (this._fbBox) return this._fbBox;
    const box = await this.page.locator('#fb').boundingBox();
    if (!box) throw new Error('#fb canvas not found');
    const [cw, ch] = await this.page.evaluate(() => {
      const c = document.querySelector('#fb');
      return [c ? c.width : 0, c ? c.height : 0];
    });
    if (!cw || !ch) throw new Error('#fb canvas has no intrinsic size');
    this._fbBox = { box, cw, ch };
    return this._fbBox;
  }

  async phoneOcr() {
    let clip = { x: 0, y: 0, width: 1015, height: 1080 };
    try {
      const { box } = await this.phoneCanvasBox();
      clip = { x: Math.max(0, box.x - 6), y: Math.max(0, box.y - 6), width: box.width + 12, height: box.height + 12 };
    } catch { /* fall back to the left region */ }
    const file = path.join(this.out, '_phone.png');
    await this.page.screenshot({ path: file, clip, timeout: 15000 });
    const { stdout } = await execFileP('tesseract', [file, 'stdout', '--psm', '3'], { timeout: 60000 });
    return stdout;
  }

  /** OCR bounds: tesseract TSV word boxes over the phone canvas. Matches any
   *  word of the label (buttons render their full text; tapping a word hits
   *  the button). Last match wins, mirroring the uiautomator path.
   *
   *  Three variants, because run 55 showed the raw frame alone is not enough:
   *  tesseract's psm-3 layout analysis DROPS button labels rendered dark on a
   *  saturated pill ("Next" on purple was invisible; body text was fine).
   *  Variants are built INSIDE the page from the #fb canvas (no extra deps):
   *   1. raw page screenshot, psm 3           — body/label text
   *   2. canvas 2x + binarize(gray<100), psm 11 — low-contrast pill buttons
   *   3. canvas 2x plain, psm 11              — sparse text, high-res labels
   *  Each variant reports coordinates in its own pixel space, so mapping is
   *  per-variant: screenshot → clip offset + page→phone scale; canvas
   *  variants are already phone space, just divided by the upscale factor. */
  async findBoundsOcr(what) {
    const { box, cw, ch } = await this.phoneCanvasBox();
    const file = path.join(this.out, '_phone.png');
    const clip = { x: Math.max(0, box.x - 6), y: Math.max(0, box.y - 6), width: box.width + 12, height: box.height + 12 };
    await this.page.screenshot({ path: file, clip, timeout: 15000 });
    const variants = [{ file, scale: 1, psm: '3', canvas: false }];
    // Run 58: word-level hits are NOT enough — "Create environment" matched the
    // word "environment" inside the body copy "…Linux environment to get
    // started" and the tap landed on a paragraph, not the CTA pill. Require
    // ALL significant words of the phrase to sit on ONE text line (clustered
    // by y-overlap and reading order), and only then tap that line's span.
    const need = String(what).toLowerCase().split(/\s+/).filter((w) => w.length > 2);
    const words = new Set(need);
    try {
      for (const [name, binarize] of [['up2bin', true], ['up2', false]]) {
        const dataUrl = await this.page.evaluate((bin) => {
          const src = document.querySelector('#fb');
          if (!src || !src.width || !src.height) return '';
          const out = document.createElement('canvas');
          out.width = src.width * 2; out.height = src.height * 2;
          const ctx = out.getContext('2d');
          ctx.imageSmoothingEnabled = true; ctx.imageSmoothingQuality = 'high';
          ctx.drawImage(src, 0, 0, out.width, out.height);
          if (bin) {
            const img = ctx.getImageData(0, 0, out.width, out.height);
            const d = img.data;
            for (let i = 0; i < d.length; i += 4) {
              const g = 0.299 * d[i] + 0.587 * d[i + 1] + 0.114 * d[i + 2];
              const v = g < 100 ? 0 : 255;
              d[i] = v; d[i + 1] = v; d[i + 2] = v;
            }
            ctx.putImageData(img, 0, 0);
          }
          return out.toDataURL('image/png');
        }, binarize);
        if (!dataUrl) continue;
        const vf = path.join(this.out, `_${name}.png`);
        fs.writeFileSync(vf, Buffer.from(dataUrl.split(',')[1], 'base64'));
        variants.push({ file: vf, scale: 2, psm: '11', canvas: true });
      }
    } catch { /* canvas unavailable or tainted — raw variant only */ }
    const sx = cw / box.width;
    const sy = ch / box.height;
    const hits = [];
    for (const v of variants) {
      let stdout = '';
      try {
        ({ stdout } = await execFileP('tesseract', [v.file, 'stdout', '--psm', v.psm, 'tsv'], { timeout: 60000 }));
      } catch { continue; }
      // Group words by OCR line (block/par/line ids in TSV cols 3-5) so a
      // phrase only matches when all its words sit on the SAME line, in
      // reading order — a lone "environment" inside body copy can never
      // stand in for the "Create environment" button again (run 58).
      const lines = new Map();
      for (const line of stdout.split('\n').slice(1)) {
        const c = line.split('\t');
        if (c.length < 12) continue;
        const text = c[11].trim();
        if (!text || !words.has(text.toLowerCase())) continue;
        let x1, y1, x2, y2;
        if (v.canvas) {
          // Canvas variant: pixels are phone pixels at v.scale zoom.
          x1 = Math.round(+c[6] / v.scale);
          y1 = Math.round(+c[7] / v.scale);
          x2 = Math.round((+c[6] + +c[8]) / v.scale);
          y2 = Math.round((+c[7] + +c[9]) / v.scale);
        } else {
          // Raw screenshot: TSV coords are clip-relative page pixels; map
          // them to PHONE pixels (what `input tap` expects) through the
          // #fb canvas rect.
          const px1 = +c[6] + clip.x - box.x;
          const py1 = +c[7] + clip.y - box.y;
          x1 = Math.round(px1 * sx);
          y1 = Math.round(py1 * sy);
          x2 = Math.round((px1 + +c[8]) * sx);
          y2 = Math.round((py1 + +c[9]) * sy);
        }
        if (!(x2 > x1 + 4 && y2 > y1 + 4 && x1 >= 0 && y1 >= 0 && x2 <= cw && y2 <= ch)) continue;
        const key = `${c[2]}|${c[3]}|${c[4]}`;
        const l = lines.get(key) || { words: [], x1: Infinity, y1: Infinity, x2: -1, y2: -1 };
        l.words.push(text.toLowerCase());
        l.x1 = Math.min(l.x1, x1); l.y1 = Math.min(l.y1, y1);
        l.x2 = Math.max(l.x2, x2); l.y2 = Math.max(l.y2, y2);
        lines.set(key, l);
      }
      for (const l of lines.values()) {
        const uniq = new Set(l.words);
        const matched = need.filter((w) => uniq.has(w)).length;
        // Single-word targets match on the word alone; multi-word phrases
        // require every significant word on that line.
        if (need.length <= 1 ? l.words.length >= 1 : matched === need.length) {
          hits.push([l.x1, l.y1, l.x2, l.y2]);
        }
      }
      // Run 56: do NOT stop at the first variant that sees a word — the raw
      // psm3 pass saw "Agree" only inside the legal paragraph (y~1240) while
      // the CTA pill (y~1460) needed the 2x-upscaled variants. Scan every
      // variant, then tap the BOTTOM-MOST hit: CTA pills sit at the bottom,
      // body paragraphs that quote the button text sit above them.
    }
    return hits.length ? hits.reduce((a, b) => (b[3] > a[3] ? b : a)) : null;
  }

  /** OCR fallback for hasText when the dump engine is broken. */
  async hasTextOcr(what) {
    try {
      const text = await this.phoneOcr();
      logLine(this.out, 'ocr.log', `[hasText] ${what}: ${JSON.stringify(text.slice(0, 300))}`);
      return text.includes(what);
    } catch { return false; }
  }

  /** Bounds of the node whose text (or content-desc) matches: [x1,y1,x2,y2].
   *  Two grep strategies (compact bridging pattern, then sed-split), full
   *  raw-output logging; the LAST valid match wins (buttons under labels). */
  async findBounds(what, { attr = 'text', contains = false } = {}) {
    let out = '';
    let needle = '';
    let boundsPat = '';
    if (this.oq && attr === 'text') {
      // Pushed helper, quote-free typed command: typing DROPS double-quote
      // characters (runs 34-37), so the needle is built device-side from the
      // raw text (bt = exact, bc = contains; A-then-B fallback is internal).
      const mode = contains ? 'bc' : 'bt';
      out = await this.term(`sh ${this.oq} ${mode} '${shellEsc(what)}'`, { timeout: 90000 }).catch(() => '');
      logLine(this.out, 'bounds.log', `[${mode}] ${what}: ${JSON.stringify(out.slice(0, 300))}`);
      const dumpDead = !out.trim() || /DUMPFAIL/.test(out);
      if (dumpDead) {
        // Dump engine dead (DUMPFAIL diagnostics make out NON-empty) — OCR
        // the phone canvas and tap by word bounding boxes instead.
        const ocrBox = await this.findBoundsOcr(what).catch(() => null);
        if (ocrBox) {
          logLine(this.out, 'bounds.log', `[ocr] ${what}: ${JSON.stringify(ocrBox)}`);
          return ocrBox;
        }
      }
    } else {
      needle = contains
        ? `${attr}=.[^"]*${xmlEsc(what)}[^"]*.`
        : `${attr}=${xmlEsc2(what)}`;
      boundsPat = 'bounds="\\[[0-9]*,[0-9]*\\]\\[[0-9]*,[0-9]*\\]"';
      const cmdA = `${UIDUMP}; grep -oE '${needle}[^>]*${boundsPat}' /data/local/tmp/u 2>/dev/null | grep -o '\\[[0-9]*,[0-9]*\\]\\[[0-9]*,[0-9]*\\]' | tail -4`;
      const cmdB = `${UIDUMP}; sed 's#><#>\\n<#g' /data/local/tmp/u | grep '${needle}' | grep -o '${boundsPat}' | tail -4`;
      out = await this.term(cmdA, { timeout: 90000 }).catch(() => '');
      logLine(this.out, 'bounds.log', `[A] ${what}: ${JSON.stringify(out.slice(0, 300))}`);
      if (!out.trim()) {
        out = await this.term(cmdB, { timeout: 90000 }).catch(() => '');
        logLine(this.out, 'bounds.log', `[B] ${what}: ${JSON.stringify(out.slice(0, 300))}`);
      }
      if (!out.trim()) {
        const diag = await this.term(`${UIDUMP}; wc -c /data/local/tmp/u; sed 's#><#>\\n<#g' /data/local/tmp/u | head -2`, { timeout: 90000 }).catch(() => '');
        logLine(this.out, 'bounds.log', `[diag] ${what}: ${diag.slice(0, 500)}`);
        return null;
      }
    }
    const flat = out.replace(/[\n\r]/g, ''); // console wrapping splits values
    const re = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/g;
    const valid = [];
    let m;
    while ((m = re.exec(flat))) {
      const [x1, y1, x2, y2] = [+m[1], +m[2], +m[3], +m[4]];
      if (x2 > x1 + 10 && y2 > y1 + 10 && x1 >= 0 && y1 >= 0 && x2 <= 1080 && y2 <= 1920) valid.push([x1, y1, x2, y2]);
    }
    if (!valid.length) {
      // No parseable coords (dump garbage / text not in the tree) — last
      // chance: OCR word boxes over the phone canvas.
      const ocrBox = await this.findBoundsOcr(what).catch(() => null);
      if (ocrBox) {
        logLine(this.out, 'bounds.log', `[ocr-late] ${what}: ${JSON.stringify(ocrBox)}`);
        return ocrBox;
      }
      return null;
    }
    return valid[valid.length - 1];
  }

  /** All EditText field bounds on screen, ordered by y (top to bottom). */
  async findEditTexts() {
    const out = this.oq
      ? await this.term(`sh ${this.oq} E`, { timeout: 60000 }).catch(() => '')
      : await this.term(
          `${UIDUMP}; sed 's#><#>\\n<#g' /data/local/tmp/u 2>/dev/null | grep 'EditText' | grep -o 'bounds="\\[[0-9]*,[0-9]*\\]\\[[0-9]*,[0-9]*\\]"' | head -6`,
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
    const out = this.oq
      ? await this.term(`sh ${this.oq} S`, { timeout: 60000 }).catch(() => '')
      : await this.term(
          `${UIDUMP}; sed 's#><#>\\n<#g' /data/local/tmp/u 2>/dev/null | grep -o 'text="[^"]*"\\|content-desc="[^"]*"' | head -40 | tr '\\n' '~'`,
          { timeout: 60000 },
        ).catch(() => '');
    if (/DUMPFAIL/.test(out)) {
      try {
        const text = await this.phoneOcr();
        return text.split(/\n+/).map((s) => s.trim()).filter(Boolean);
      } catch { /* OCR unavailable */ }
    }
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

/** Quote a literal as text="..." for grep (double quotes are shell-escaped). */
function xmlEsc2(s) {
  return shellEsc(String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '\\"'));
}

/** Escape a literal for grepping inside uiautomator's XML (e.g. & → &amp;). */
function xmlEsc(s) {
  return shellEsc(String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;'));
}

function logLine(outDir, file, line) {
  fs.appendFileSync(path.join(outDir, file), `${line}\n`);
}

export { sleep };
