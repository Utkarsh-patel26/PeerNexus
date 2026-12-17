# SHA-1 in the native engine

A download checks every piece with SHA-1, so every byte is hashed once. The profile of the native engine on a 2 GB loopback
download (`.github/workflows/bench-loopback.yml`, perf with symbols) put **49 % of its CPU in the JDK's plain Java
SHA-1** (`sun.security.provider.SHA::implCompress0` 43 %, `ByteArrayAccess::b2iBig64` 6 %).

The JVM does not have this problem: HotSpot sees at start-up that the CPU has the SHA instructions and uses a stub that
runs at 1.4 to 2 GB/s. A GraalVM native executable decides at build time, from the CPU features it may assume
(`-march`), and `-march=compatibility` (what the engine used, so that one build runs everywhere) assumes none.

Measured with `scripts/native/trial/Sha1Trial.java` (`.github/workflows/sha1-trial.yml`), MB/s of SHA-1 over 1 GB:

| Runner | JVM (JIT) | native, plain build | native, with the SHA features |
|---|---:|---:|---:|
| Linux x86-64 (AMD EPYC, SHA-NI) | 1962 to 2124 | 311 to 377 | 1824 to 2144 (`-march=native`: 1854 to 2144) |
| Windows x86-64 | 1766 | 274 | 1770 (`-march=native`: 1769) |
| macOS arm64 (Apple silicon) | 1387 to 1664 | 145 to 200 | 1611 (`-H:CPUFeatures=FP,ASIMD,CRC32,LSE,SHA1,SHA2,AES,PMULL`); `-march=native` 1481 to 1780 |

Tried and rejected:

* `-H:RuntimeCheckedCPUFeatures=SHA`: the option exists ("a less optimized variant will be executed if the feature is
  missing") but the SHA-1 stub is not one of the operations that use it: 311 MB/s, no change.
* `-march=x86-64-v2` and `x86-64-v3`: no SHA in either level: 376 MB/s.
* `-march=native` on the build machine: fast, but it also assumes everything else that machine has (AVX-512 on one runner,
  newer Arm extensions on another), so a binary built so can stop on a user's machine. Naming the features is safe.

## What this means

A build that names the SHA features stops with an illegal-instruction error on a CPU without them. Which CPUs have them:

* Apple silicon: all (M1 and newer have SHA1, SHA2, AES, PMULL, CRC32 and LSE). One engine, the fast one.
* x86-64: AMD from Zen (2017), Intel from Ice Lake (2019, mobile) and Rocket Lake / Alder Lake (desktop). **Not** Intel's
  Skylake to Comet Lake generations (2015 to 2020), which are still common. So x86-64 gets **two builds** of the same
  engine, `peernexus` (any x86-64) and `peernexus-sha`; the shell asks the CPU (`is_x86_feature_detected!("sha")`) and
  starts the right one (`engine_name` in `src-tauri/src/main.rs`).

The cost is the size of a second engine in the Windows, Linux and Intel macOS installers (see `docs/native/installers.md`).
The headless engine built for servers and the Docker image run on the JVM or the plain build.
