# What the desktop app costs in memory

Measured by `scripts/native/desktop_check.py` in CI (`.github/workflows/desktop.yml`: the real shell, the real web view and
the native engine, on a clean runner), and taken apart per process by `scripts/native/app_memory.py`. Two figures are
reported: **resident** (what the process list shows; it counts every shared library once per process, so a web view's
five processes count the same system DLLs five times) and **private** (memory only that process holds; what a task manager's
"memory" column is closest to). The budgets are on **private** memory. Budgets: `docs/native/desktop-budgets.json`.

## Where it stands (CI runners, native engine)

| | Windows | macOS (Apple silicon) | Linux (WebKitGTK, Xvfb, no GPU) |
|---|---:|---:|---:|
| Idle, window open, private | **193 to 200 MB** | **144 MB** | 548 MB |
| During a download from 100 seeders, private | **266 to 271 MB** | **174 to 183 MB** | 605 MB |
| Closed to the tray, private | **43 to 48 MB** | n/a | n/a |
| Idle, resident (before any work, first measurement) | 418 MB | 324 MB | 895 MB |
| Idle, resident (now) | 368 MB | 309 MB | 885 MB |
| Target of this work | idle 150, load 220, tray 80 | idle 150, load 220 | none was set |
| Budget now enforced | idle 215, load 290, tray 80 | idle 150, load 220 | idle 620, load 690 |
| Met | tray yes; idle and load **no** | **yes** | n/a |

## Who holds it (idle, private MB)

| Process | Windows | macOS | Linux |
|---|---:|---:|---:|
| The page itself (renderer) | 79 to 85 | in the web content process | 450 (web process, below) |
| Web view browser process | 63 to 67 | 106 (WebKit group: content, networking) | |
| Network service | 11 | | 73 (network process) |
| The native engine (`peernexus`) | 24 | 14 | 41 |
| The shell (Tauri, tray, window) | 10 | 24 | 51 |
| Storage service, crashpad | 5 | | |
| **Total** | **~195** | **~144** | **~548** |

## What was cut, and what each cut did

* **Closing the window closes the web view** (`src-tauri/src/main.rs`): the app goes on in the tray and "Open" makes the window
  again. A hidden window still holds all five web view processes; destroyed, it holds none. Tray: 113 MB resident /
  61 MB private (local) before, **43 to 48 MB private on CI** after.
* **WebView2 flags** (`additional_browser_args`): GPU work in the browser process, one renderer, no background networking,
  extensions, pings or component updates; and `SetMemoryUsageTargetLevel(LOW)` when the window opens or is hidden.
  About 13 MB private (local Windows).
* **The engine** was already small (native image, 30 MB idle): 24 MB private on Windows, 14 on macOS.
* **The Noise channel** allocates 0.35 bytes per payload byte instead of 7.8, so the engine's heap stays lower during a download
  (`NoiseAllocationTest`).

## What was tried and did not help (Windows, `scripts/native/memory_trials.py`, CI, same run)

Private memory in MB with each setting; the first set run twice shows the noise between two identical runs (193 to 200, so
about ±6 MB):

| Setting | Private |
|---|---:|
| as shipped | 193.4 / 199.7 |
| `--disable-gpu` | 201.4 |
| network service inside the browser process | 199.8 |
| V8 small young generation (`--js-flags=--max-semi-space-size=1 ...`) | 199.7 |
| V8 lite mode | 200.0 |
| no site isolation | 197.3 |
| no spare renderer, prerender or back-forward cache | 204.4 |
| small raster and tile memory | 204.6 |

None is outside the noise, so none was kept. What is left is the web view's own floor: the browser process (63 to 67) and
the network service (11) are there for any page, and the renderer (79 to 85) holds the JavaScript engine and the page's heap.
(A page with nothing on it was not measured, so how much of the renderer is ours and how much is the engine's is not known;
that is the first thing to measure if the interface is made lighter.)

## Why the 150 MB target is not reachable on Windows, and what it would cost

The Windows total is the web view (about 160 MB of the 195) plus the engine and the shell (35 MB). The web view is what Microsoft
ships as WebView2 (Chromium): its browser process, network service, storage service and renderer are there for any page.
We cannot take processes out of it, and the flags above are everything it exposes. To reach 150 MB the app would have to:

1. **Not use a web view for the window.** A native UI toolkit (Win32 or WinUI, or an immediate-mode GUI) for the screens: one
   process of 40 to 60 MB total. That is a rewrite of the interface (the web interface is also what the browser guest page,
   the remote access and the phone use), and it loses the watch-party video grid, which is WebRTC in a page.
2. **Or ship its own, smaller web engine** (a trimmed Chromium or a WebKit build): the installer grows by many tens of MB and the
   engine would need security updates from us, which WebView2 gets from Windows Update.

Neither is worth 45 MB. The budget is set on what the system gives (215 idle, 290 under load, one run's noise above the
measured 200 and 271), with the tray figure (43 to 48 against 80) the user sees most of the time.

**macOS** is at target (144 against 150; 174 to 183 against 220): WKWebView shares most of its engine with the system.
**Linux** has no target because WebKitGTK in a virtual display without a GPU draws everything in software and keeps a
large surface per view (the web process alone is 450 MB private in CI); on a real desktop with a GPU the figure is probably
lower, but nobody has measured it, so the 620/690 budget is only a guard against growth, not a promise.
