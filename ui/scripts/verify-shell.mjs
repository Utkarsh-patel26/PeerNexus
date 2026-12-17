// The desktop shell, as a person meets it, in the real app on Windows: the real peernexus-shell.exe with its web view (WebView2),
// driven through the web view's debugging port. Checked:
//   * the window opens on the engine's page and the page is the app (title, side bar)
//   * a second start hands its link to the first and ends (single instance); the page shows "A link was opened"
//   * closing the window leaves the app and the engine running with no web view (close to the tray)
//   * a link opened while only the tray is there brings the window back, on that link
//   * a peernexus:// link is taken the same way (the scheme's hand-off), the first copy keeps running
// Not driven: the tray's own menu (Open, Quit) which the operating system draws; and there are no system notifications, the
// messages are in the page (checked by `npm run states` and the toast screens).
//   node scripts/verify-shell.mjs --app ..\src-tauri\target\release\peernexus-shell.exe
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';

const app = process.argv[process.argv.indexOf('--app') + 1];
if (!app || !existsSync(app)) { console.error('usage: node scripts/verify-shell.mjs --app <peernexus-shell.exe>'); process.exit(2); }
if (process.platform !== 'win32') { console.log('shell: the web view of this system has no debugging port; run on Windows'); process.exit(0); }

const data = mkdtempSync(join(tmpdir(), 'pn-shell-'));
const PORT = 9333;
const env = { ...process.env, PEERNEXUS_DATA_DIR: data, PEERNEXUS_PASSWORD: 'shelle2e', PEERNEXUS_DEBUG_PORT: String(PORT), WEBVIEW2_USER_DATA_FOLDER: join(data, 'webview') };
const MAGNET = 'magnet:?xt=urn:btih:3a2f9c20b7e41d5586c9a0f3e1b2d4c7a98e5f1a&dn=Shell+E2E';
const steps = [];
const failures = [];
const step = async (name, fn) => {
  try { await fn(); steps.push(`ok   ${name}`); } catch (e) { failures.push(`${name}: ${e.message}`); steps.push(`FAIL ${name}: ${e.message}`); }
};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const until = async (what, fn, seconds) => { const end = Date.now() + seconds * 1000; let last; while (Date.now() < end) { try { const v = await fn(); if (v) return v; } catch (e) { last = e; } await sleep(500); } throw new Error(`${what} did not happen in ${seconds} s${last ? ` (${last.message})` : ''}`); };
const cdpUp = async () => { try { return (await fetch(`http://127.0.0.1:${PORT}/json/version`)).ok; } catch { return false; } };
const health = async () => { try { return (await fetch('http://127.0.0.1:8080/health')).ok; } catch { return false; } };
const alive = (child) => child.exitCode === null && child.signalCode === null;

const first = spawn(app, [], { env, stdio: 'ignore' });
let browser;
const pageOf = async () => {
  browser = await chromium.connectOverCDP(`http://127.0.0.1:${PORT}`);
  return await until('the page of the app', () => browser.contexts().flatMap((c) => c.pages()).find((p) => p.url().startsWith('http://127.0.0.1:8080')), 60);
};
let page;
try {
  await step('the window opens on the engine with the web view', async () => {
    await until('the web view debugging port', cdpUp, 90);
    page = await pageOf();
    // a new data folder starts on the first-run screen: say it was seen, and go to the dashboard
    await page.waitForSelector('text=PeerNexus', { timeout: 60000 });
    await page.evaluate(() => { localStorage.setItem('peernexus.setup', 'done'); location.hash = '#/dashboard'; });
    await page.reload();
    await page.waitForSelector('nav >> text=Dashboard', { timeout: 60000 }).catch(async () => { throw new Error(`no side bar; the page says: ${(await page.evaluate(() => document.body.innerText)).replace(/\s+/g, ' ').slice(0, 300)}`); });
    if (!(await page.title()).includes('PeerNexus')) throw new Error(`the title is "${await page.title()}"`);
  });
  await step('the page is the app, connected to its own engine', async () => {
    await page.waitForFunction(() => /Engine connected/.test(document.body.innerText), null, { timeout: 60000 }).catch(async () => { throw new Error(`not connected; the page says: ${(await page.evaluate(() => document.body.innerText)).replace(/\s+/g, ' ').slice(0, 300)}`); });
  });
  await step('a second start hands its link to the first and ends; the page shows the link', async () => {
    const second = spawn(app, [MAGNET], { env, stdio: 'ignore' });
    await until('the second start to end', () => !alive(second), 30);
    if (!alive(first)) throw new Error('the first copy ended');
    await page.waitForSelector('[role=dialog][aria-label="A link was opened"]', { timeout: 30000 });
    await page.getByRole('button', { name: 'Not now' }).click();
  });
  await step('a peernexus:// link is taken the same way and the first copy runs on', async () => {
    const second = spawn(app, ['peernexus://share/0000000000000000000000000000000000000000'], { env, stdio: 'ignore' });
    await until('the second start to end', () => !alive(second), 30);
    if (!alive(first)) throw new Error('the first copy ended');
    if (!(await health())) throw new Error('the engine stopped answering');
  });
  await step('closing the window leaves the engine running with no web view (tray)', async () => {
    await browser.close().catch(() => {});
    const r = spawnSync('powershell', ['-NoProfile', '-Command', `$p = Get-Process -Id ${first.pid}; if (-not $p.MainWindowHandle) { exit 3 }; [void]$p.CloseMainWindow()`]);
    if (r.status === 3) throw new Error('the app has no window to close');
    await until('the web view to go', async () => !(await cdpUp()), 40);
    if (!alive(first)) throw new Error('the app ended with its window');
    if (!(await health())) throw new Error('the engine stopped with the window');
  });
  await step('a link opened while only the tray is there brings the window back on that link', async () => {
    const second = spawn(app, [MAGNET], { env, stdio: 'ignore' });
    await until('the second start to end', () => !alive(second), 30);
    await until('the web view debugging port', cdpUp, 60);
    page = await pageOf();
    await page.waitForSelector('[role=dialog][aria-label="A link was opened"]', { timeout: 60000 });
  });
} finally {
  await browser?.close().catch(() => {});
  spawnSync('taskkill', ['/PID', String(first.pid), '/T', '/F']);
}
for (const s of steps) console.log(s);
if (failures.length) { console.error(`${failures.length} step(s) failed`); process.exit(1); }
console.log(`shell: ${steps.length} steps ok in the real app`);
