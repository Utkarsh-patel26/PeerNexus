// Compare an isolated, headless dashboard with the browser default and software compositing.
// Run after npm run build. No installed application or persistent browser profile is changed.
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { chromium } from 'playwright-core';
import { newPage, open, serve } from './lib.mjs';

const run = promisify(execFile);

// Restrict Windows counters to the process tree reported for this browser by CDP.
async function windowsCounters(ids) {
  if (process.platform !== 'win32') return null;
  const script = `
    $ErrorActionPreference = 'Stop'
    $ids = $env:PN_RENDER_PIDS.Split(',') | ForEach-Object { [int]$_ }
    $rows = @()
    foreach ($i in 1..5) {
      $memory = Get-CimInstance Win32_PerfFormattedData_GPUPerformanceCounters_GPUProcessMemory |
        Where-Object { $_.Name -match '^pid_(\\d+)_' -and $ids -contains [int]$Matches[1] }
      $engines = Get-CimInstance Win32_PerfFormattedData_GPUPerformanceCounters_GPUEngine |
        Where-Object { $_.Name -match '^pid_(\\d+)_' -and $ids -contains [int]$Matches[1] }
      $rows += [PSCustomObject]@{
        dedicatedBytes = ($memory | Measure-Object -Property DedicatedUsage -Sum).Sum
        sharedBytes = ($memory | Measure-Object -Property SharedUsage -Sum).Sum
        busiestEnginePct = ($engines | Measure-Object -Property UtilizationPercentage -Maximum).Maximum
      }
      Start-Sleep -Milliseconds 1000
    }
    $rows | ConvertTo-Json -Compress`;
  try {
    const { stdout } = await run('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
      env: { ...process.env, PN_RENDER_PIDS: ids.join(',') }, windowsHide: true, timeout: 30000
    });
    return JSON.parse(stdout);
  } catch (error) {
    console.warn('GPU counters unavailable', error.code);
    return null;
  }
}

async function trial(base, software) {
  let browser;
  for (const channel of ['msedge', 'chrome']) {
    try {
      browser = await chromium.launch({ channel, headless: true, args: software ? ['--disable-gpu'] : [] });
      break;
    } catch { /* try the other installed browser */ }
  }
  if (!browser) throw new Error('No installed Edge or Chrome');
  try {
    const cdp = await browser.newBrowserCDPSession();
    const { page } = await newPage(browser);
    await open(page, base, 'neon-district', 'dashboard', { still: false, fx: 70 });
    await page.waitForTimeout(2000);
    const { gpu } = await cdp.send('SystemInfo.getInfo');
    const sample = async () => (await cdp.send('SystemInfo.getProcessInfo')).processInfo;
    const before = new Map((await sample()).map(p => [p.id, p.cpuTime]));
    const start = performance.now();
    const [counters] = await Promise.all([windowsCounters([...before.keys()]), page.waitForTimeout(8000)]);
    const after = await sample();
    const seconds = (performance.now() - start) / 1000;
    const cpu = after.reduce((sum, p) => sum + (before.has(p.id) ? p.cpuTime - before.get(p.id) : 0), 0);
    return { software, version: browser.version(), compositing: gpu.featureStatus.gpu_compositing,
      seconds, cpuPct: cpu * 100 / seconds, counters };
  } finally {
    await browser.close();
  }
}

const server = await serve();
try {
  for (const software of [false, true, true, false, false, true]) {
    console.log(JSON.stringify(await trial(server.base, software)));
  }
} finally {
  server.close();
}
