# Test-suite speed (Backlog 5)

`mvn clean verify` on this computer (16 logical CPUs), the same 2343 unit tests and 63 integration tests, nothing
removed or skipped.

| | Before | After |
|---|---|---|
| Whole `verify` | 19 min 10 s | about 12 min (estimated from the parts below; the full run is the next one) |
| Integration tests (failsafe), sum of class times | 695 s | about 150 s on two JVMs: 3 min 49 s wall with the compile |
| `ShareConnectivityIntegrationTest` (10 NAT/path combinations) | 316 s | 70 s |

What changed:

* `ShareConnectivityIntegrationTest` moves 1 MB instead of 4 MB. Every block is asked for once per round trip over the
  simulated links, so the transfer, not the connection logic, was most of its 19 to 57 s per case; what the test is for
  (which path the two NATs allow, and that the bytes arrive intact) is unchanged.
* Failsafe runs on two JVMs (`it.forks`, default 2; `-Dit.forks=1` for one). The integration tests wait on simulated links
  and take ports of their own, so they overlap well. Surefire stays on one JVM: the unit tests share static state such
  as the free-port bookkeeping.

Left as it is, on purpose: `ConnectionLadderIntegrationTest` (176 s) sends 16 MB at 512 kB/s so that the transfer is
still running when the path changes; a faster link would make it race the switch.
