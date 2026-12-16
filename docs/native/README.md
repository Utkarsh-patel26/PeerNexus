# The native daemon

`peernexus` (the headless program: `serve`, `download`, `magnet`, `get`, `share`, `doctor`, `create`, `bench`, `room`,
`relay`...) can be built as a native executable with GraalVM `native-image`. It has no JavaFX and no Java runtime to
install, starts in milliseconds and keeps a small resident set. `Main` is its entry point; a test,
`DaemonIsolationGuardTest`, fails if anything of JavaFX becomes reachable from it.

## Build

```
mvn -B -q compile
mvn -B -q dependency:build-classpath -Dmdep.outputFile=native-cp.txt -Dmdep.includeScope=runtime
# the class path, then:
sh scripts/native/build.sh "target/classes:<jars>" native-out
```

`.github/workflows/native.yml` does this on Linux, macOS and Windows (GraalVM Community 21), then runs
`scripts/native/native_check.py` against the executable. The reflection and resource configuration was recorded with the
native-image tracing agent (the share/get flow, `serve`, `id`, `doctor`, `--version`) and is in
`src/main/resources/META-INF/native-image/com.example/peernexus/`. Heap bounds (160 MB, young generation 24 MB) are set at
build time in `build.sh`.

## Budgets and the check

`scripts/native/native_check.py` fails the job when:

* `--version` does not answer, or a file shared with `share` does not arrive byte for byte through `get`;
* one download from 200 seeders on the loopback (`scripts/native/loadtest.py`: a tracker and 200 seeders in one process,
  nothing leaves the machine) does not complete identically or connects fewer than 150 of them;
* a figure is over its budget in `budgets.json`: start to open port 300 ms, idle resident memory 50 MB, resident memory
  of the 200-seeder download 150 MB (the memory figures are read on all three systems);
* a figure is more than 20% worse than this operating system's entry in `baseline.json` (a figure under 100 ms is compared from 100 ms: below that the noise exceeds 20%). The baselines were taken from
  the first green CI run of each operating system (run 49548386188), because a runner is not this
  machine. On CI: Linux 8 ms, 30.4 MB idle, 72.1 MB with 200 seeders; macOS 44 ms, 23.4 MB, 79.7 MB; Windows 66 ms, 18.7 MB, 90.6 MB.

## Measured (Linux, build in the GraalVM 21 container, run in a plain Linux container, 16 cores)

| | Native executable | JVM (`java -jar`, 512 MB heap) | JVM, lean flags (`-Xmx256m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC`) | Budget |
|---|---|---|---|---|
| Start to open port | 14 ms | about 1.5 s | about 1.5 s | 300 ms |
| Idle resident memory | 23 MB | about 150 MB | not measured | 50 MB |
| One download from 200 seeders, peak | 99.7 MB | not measured | not measured | 150 MB |
| Real download (Ubuntu ISO, 90 s), peak | 69.7 MB at 9.9 MB/s | 362 MB at 9.2 MB/s, CPU 31 % | 169 MB at 9.2 MB/s, CPU 23 % | |
| File size | 38 MB | 90 MB jar + JRE | same | |

There is no jlink fallback any more: the native build works on all three systems in CI, so it was removed (Part L). The JVM figures are from `docs/bench/runs/native-2` and `native-4-c1` (120 s, same
link), not from this check.

Where these numbers come from: `docs/bench/runs/native1` and `native2` (the Ubuntu ISO, 90 s each) and the output of
`native_check.py` of the day. Run on one machine, one link, one day.

## Baseline changes

- 2026-12-17 (linux): size 39.2 -> 47.1 MB and load RSS 72.1 -> 79.8 MB, measured by the first CI run on the watch-party branch (movie sharing, moderation, call signalling and the new web UI). Windows (+3.4 MB) and macOS (+3 MB) stayed inside 20 %. The budgets (startup 300 ms, idle 50 MB, load 150 MB) are untouched and met by a wide margin. Why Linux grew more than the other two is an open item for Part R.

## The whole desktop app (Part L)

`scripts/native/desktop_check.py`, run by `.github/workflows/desktop.yml` on Windows, macOS and Linux: it starts the
Tauri shell with the native engine as its sidecar, lets it settle, takes the resident memory and CPU of the app and
everything it started (summed, so shared pages count once per process: an upper bound), then adds a 256 MB download from
100 seeders on loopback and takes the peak. Budgets are in `docs/native/desktop-budgets.json`, baselines (+20 % fails) in
`docs/native/desktop-baseline.json`, taken from the first green CI run of each system.

| First CI run (2026-12-17) | Idle, whole app | Of which web view | Of which shell | Of which engine | During a download |
|---|---|---|---|---|---|
| macOS (WKWebView) | 324 MB | 176 MB | 114 MB | 35 MB | 418 MB |
| Linux (WebKitGTK under Xvfb, software rendering) | 895 MB | 653 MB | 197 MB | 45 MB | 972 MB |
| Windows (WebView2) | not yet measured on CI; a local run with the JVM stand-in sidecar showed web view 358 MB, shell 25 MB | | | | |

The engine is small on every system (35 to 45 MB idle); what the user's computer pays for is the operating system's web
view, which this app does not control. The Linux figure is inflated by the headless display's software rendering.
