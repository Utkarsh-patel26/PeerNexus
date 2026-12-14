# First real test: a file from one network to another

This is the shortest path to seeing PeerNexus do what it is for: send a file from a computer behind one router to a
computer behind another, with nothing in between that you do not run yourself. Plan on half an hour the first time.

You need:

- two computers on **different networks** (for example one on Jio and one on Airtel, or a laptop on mobile hotspot),
  each with the same `jtorrent-gui.jar` and Java 21;
- one computer on the internet that both can reach, to run the **relay** (see below).

PeerNexus ships no relay address and never uses anybody else's: without a relay it still works on one network and
wherever the other side can reach you directly, which on home and mobile connections is often not the case.

## 1. Run a relay

The relay stores no files and sees no file names. Both computers connect out to it; it forwards already encrypted
frames between two authenticated nodes, and it tells each node what address it sees it at so the two can then try to
connect directly (hole punching). Most transfers move to that direct connection within a few seconds and the relay only
carries the first moments; when no direct connection is possible the relay carries the whole transfer.

### Option A: a laptop at home with a port forward

1. Find the laptop's local address (`ipconfig` / `ip addr`), for example `192.168.1.20`.
2. In the router's settings forward **TCP 7700** and **UDP 7700** to that address.
3. Find your public address (search "what is my ip"), or set up a dynamic DNS name. Call it `relay.example.org` below.
4. On the laptop: `java -jar jtorrent-gui.jar relay --tcp-port 7700 --udp-port 7700 --http-port 7701`.
5. From another network, `nc -vz relay.example.org 7700` should connect. If it does not, the forward is wrong, or the
   provider blocks inbound ports (many mobile and some fibre connections do: use option B).

### Option B: a free cloud VM

Any small VM with a public address will do (an always-free tier is enough; the relay needs little memory and the
bandwidth you give it).

1. Open **TCP 7700**, **UDP 7700** in the VM's firewall / security group. Keep 7701 closed (`/healthz`, `/metrics`).
2. Install Java 21 (`sudo apt install openjdk-21-jre-headless`), copy `jtorrent-gui.jar`.
3. `java -jar jtorrent-gui.jar relay --tcp-port 7700 --udp-port 7700 --http-port 7701`
   (or `docker run -d --restart unless-stopped -p 7700:7700 -p 7700:7700/udp peernexus relay`).
4. Check from your own machine: `curl http://<vm-address>:7701/healthz` should print `ok` if you opened it for the test.

To let links carry the relay's address (so a recipient who has never heard of it can use it), put a web server with
TLS in front and open the relay's WebSocket port: see "Running a relay" in the README. For this first test you can skip
that: the sender publishes the relay in the DHT record, and the recipient finds it there.

## 2. Tell both computers about the relay

In `config.json` (next to the jar; the file is created on first run) on **both** computers:

```json
{ "relays": ["tcp://relay.example.org:7700"] }
```

Keep the other settings as they are. Do not copy a relay address from somebody else's page: you are trusting the
relay with the fact that the two of you talk, though not with what you send (the content is encrypted end to end).

### Check each computer first

On both computers run `java -jar jtorrent-gui.jar doctor` (add `--json` to send the result). It prints something like

```
IPv4:            available
IPv6:            not available
Public address:  203.0.113.45:6881, 203.0.113.45:6881
NAT:             cone NAT (the same outside port for every destination)
Port mapping:    not available (router did not open a port)
Carrier-grade NAT: not detected
Relay:           tcp://relay.example.org:7700 (reachable, 38 ms)

Expected: Direct connections likely
```

What to look for: `Relay: ... reachable` on both sides (if not, fix that before anything else); `Expected: Will use
relay for most peers` means a carrier-grade or symmetric NAT: the transfer will work but through the relay. Two
different public addresses with different ports means a symmetric NAT. With one relay the doctor cannot tell cone from
symmetric; it says so.

## 3. Share on one side

```bash
java -jar jtorrent-gui.jar share ./some-file.zip
```

It prints something like

```
Sharing some-file.zip (734003200 bytes)
Link: peernexus://s/...
Keep this running while the other side downloads. Press Ctrl+C to stop.
```

Leave it running. Send the whole `Link:` line to the other person (any chat will do).

## 4. Get on the other side

```bash
java -jar jtorrent-gui.jar get "peernexus://s/..." ./downloads
```

You should see, within a few seconds,

```
Connected to the sender via relay
Connected to the sender via punched
```

The first line means the transfer has started through the relay; the second means a direct connection was opened
through both routers and took over. A transfer that stays on `relay` still works, only slower and through the relay's
bandwidth. In the GUI the same information is the **Via** column of the peer list; over REST it is the `via` field of
`GET /api/peers`.

| Via | Meaning |
|---|---|
| `LAN` | the sender is on the same network |
| `direct IPv6` / `direct IPv4` | straight to a public address (or a forwarded port) |
| `punched` | direct, after punching through both routers |
| `relay` | through your relay |

## 5. If it does not work

| What you see | What it means |
|---|---|
| `Can't reach the sender ... names no relay` | the link has no relay and the sender is not reachable directly. Make sure the **sender** has `relays` configured *before* running `share`, and share again. |
| `The sender could not be reached through any relay` | the relay is down, blocked, or the sender is not connected to it. On the sender, the line `Link:` should be followed by no relay warning; check `curl http://<relay>:7701/healthz`. |
| it hangs at `Connected to the sender via relay` with no progress | both sides are connected and the sender is not unchoking: look at the sender's console and `debug dump`. |
| it stays on `relay` forever | punching failed. That is expected when **both** networks use carrier-grade NAT with symmetric mapping (some mobile connections), and it is not an error. |

## 6. What to send back

If something failed, run these on both computers right after the failure and send the output (no passwords or keys are
included):

```bash
java -jar jtorrent-gui.jar debug dump --output ./dump
java -jar jtorrent-gui.jar id
java -jar jtorrent-gui.jar doctor --json
```

and tell us: which provider and connection type each side is (Jio fibre, Airtel mobile hotspot, ...), the exact
`Connected to the sender via ...` lines, how long each took, and the relay's `curl http://<relay>:7701/metrics` output.

