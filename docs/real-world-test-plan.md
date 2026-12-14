# Real-world test plan

The automated tests run a network emulator on one computer: NAT types, carrier-grade NAT, a relay, a relay that
drops. They cannot say what a particular Indian (or any other) carrier really does. This plan is for you to run on real
networks and write the results in. Plan on about 20 minutes per row once the relay is up.

## Before you start

1. A relay that both sides can reach: [docs/first-real-test.md](first-real-test.md) (a VM with TCP/UDP 7700) or
   [deploy/relay/](../deploy/relay/) (compose + Caddy on 443). The relay's health port is not open to the internet on
   purpose, so check it from the side under test: `java -jar jtorrent-gui.jar doctor` and read the `Relay:` line.
2. The same build on both computers (`java -jar jtorrent-gui.jar --version` prints the same text).
3. In `config.json` of **both** computers: `"relays": ["https://relay.example.org"]` (or `tcp://host:7700`).
4. A test file you can compare: 200 MB is enough to see the speed and the path change.
   `head -c 200M /dev/urandom > test.bin` and `sha256sum test.bin` (Windows: `certutil -hashfile test.bin SHA256`).
5. Turn logging up on both sides while you test: `"logLevel": "DEBUG"` and `"logFile": "peernexus.log"` in `config.json`.

## The commands for every row

On the **sender** (`A`):

```bash
java -jar jtorrent-gui.jar doctor --report A-doctor.zip   # prints the check and writes a redacted bundle
java -jar jtorrent-gui.jar share test.bin                 # prints the link; leave it running
```

On the **receiver** (`B`), with the link copied whole (it contains `&k=` only for `--private` shares):

```bash
java -jar jtorrent-gui.jar doctor --report B-doctor.zip
java -jar jtorrent-gui.jar get "<link>" -o ./received     # prints "Connected to the sender via <path>" as it changes
```

Then compare: `sha256sum received/test.bin` must equal the sender's. Note the speed shown at the end and every
`Connected to the sender via ...` line. For the private-share check run one row again with `share --private`.

## Where the results and logs are

| What | Where |
|---|---|
| The path used (`via`) | the `Connected to the sender via ...` lines of `get`; the *Via* column of the peer list in the GUI; `GET /api/peers` field `via` |
| The reachability check | `doctor` (text) or `doctor --json`; Tools > Network in the GUI |
| A bundle to attach to a report | `doctor --report file.zip` (share links, keys, passwords, the end of every IP address, node ids and your home folder are removed; check it before sending) |
| Logs | the file named by `logFile` in `config.json`; the GUI's log panel; for a relay `docker compose logs relay` or `journalctl -u peernexus-relay` |
| Relay load | `curl http://127.0.0.1:7701/metrics` on the relay machine |

What the `via` labels mean: **LAN** same network, **direct IPv6** and **direct IPv4** a direct connection over the
internet, **punched** a direct connection opened through both routers with the relay's help, **relay** everything goes
through the relay (slower, capped by the relay's settings).

## Scenarios

Fill the last three columns. "Expected doctor" is what `doctor` should say on that side; if it says something else, note
it: that is the most useful thing this test can find.

| # | Scenario | Setup | Expected doctor (each side) | Expected path | Actual path | Speed (MB/s) | Result and notes |
|---|---|---|---|---|---|---|---|
| 1 | Same Wi-Fi | A and B on one router | NAT: none or cone; relay reachable; "Direct connections likely" | LAN | | | |
| 2 | Jio mobile to Airtel fiber | A on a Jio phone hotspot, B on Airtel fiber | A: carrier-grade NAT likely (the address the relay sees is not the router's; often IPv6 available); B: cone NAT, IPv4 | punched; or direct IPv6 when both have it; relay if the punch fails | | | |
| 3 | Jio mobile to Jio mobile | two phones' hotspots, both Jio | both: carrier-grade NAT; often IPv6 | direct IPv6 if both have it; otherwise punched or relay | | | |
| 4 | Airtel mobile to BSNL broadband | A Airtel hotspot, B BSNL home | A: carrier-grade NAT; B: NAT type may be symmetric or cone, may have no IPv6 | punched or relay | | | |
| 5 | India to abroad | A in India (any), B on a home connection in another country | per side as above | punched or direct; relay at worst | | | |
| 6 | A network that blocks UDP | B on a college or office network that only allows web traffic | B: "Will use relay for most peers"; relay reachable only through `https://` on 443 | relay (carried over WebSocket on 443) | | | |
| 7 | Phone hotspot to home Wi-Fi | A on a hotspot, B on home Wi-Fi | A: carrier-grade NAT; B: cone or symmetric | punched or relay | | | |
| 8 | Sender's network changes mid-transfer | start as row 2; once about 30% has arrived, on A switch from Wi-Fi to the hotspot (or unplug the cable) | A: new addresses after the change | the path changes (for example direct to relay to punched) and the transfer **completes**; the hash matches | | | |

Row 6 needs `"relays": ["https://relay.example.org"]` (port 443): that is the only form a network that lets web traffic
out will allow. If `doctor` says the relay is not reachable there, the network blocks it too (see below).

## What to record

For each row: the two `doctor` outputs (or the two `doctor --report` bundles), the `Connected to the sender via` lines,
the time to the first byte (from pressing Enter on `get` until the first progress), the speed, and whether the hash
matched. Anything surprising in the logs goes in the notes.

Send the bundles with the table; nothing in them identifies the sender, the receiver or the file.

## What a failure can mean

| You see | Likely cause | What to try |
|---|---|---|
| `Can't reach the sender` after about 30 s, no relay in the link | the link has no relay and no direct path exists | put a relay in the sender's `config.json` and share again |
| `doctor`: relay not reachable | a firewall blocks the relay's port, or the name does not resolve | use `https://` on 443; check the relay machine's firewall |
| the path stays `relay` although both are cone NATs | one router changes the source port per destination (the doctor may say "symmetric") or the punch window was missed | run `doctor` on both; try again; note it |
| speed far below the relay's cap | the relay's per-node limit (`PEERNEXUS_RELAY_NODE_KBPS`, default 25000 kbps) | raise it on the relay |
| the transfer stops when the sender's network changes and does not come back | a re-dial to the relay failed | check `doctor` on the sender after the change; send the log |
