# Relay hardening checklist

A relay forwards encrypted frames between authenticated PeerNexus nodes. It stores no files and cannot read what it
forwards, so the risks are bandwidth, availability and the machine itself. Tick each line before telling anyone the
address.

## The machine
- [ ] A small VM that does nothing else, patched, with automatic security updates on.
- [ ] SSH by key only (`PasswordAuthentication no`), no root login, ideally limited to your own address.
- [ ] A firewall that allows only: 22 (from you), 80 and 443 (Caddy), 7700/tcp and 7700/udp. **7701 stays closed**
      (`/metrics` and `/healthz` are for this machine and your monitoring only).
- [ ] The relay runs as its own unprivileged user (`DynamicUser` in the systemd unit, or the container's `appuser`),
      with no capabilities, a read-only file system and `no-new-privileges` (all set in the files here).

## The relay
- [ ] `PEERNEXUS_RELAY_NODE_KBPS` and `PEERNEXUS_RELAY_GLOBAL_KBPS` set to what your provider's bandwidth allowance can
      carry: **every relayed byte counts twice (in and out) against it.** Example: 100000 kbps flat out is about
      1 TB a day, 25000 kbps (the default per node) about 270 GB. Set the total to what you can pay for.
- [ ] `PEERNEXUS_RELAY_SESSION_MB` set (the default 4096 cuts one relayed connection after 4 GiB), and the session
      limits left at their defaults or lower.
- [ ] `PEERNEXUS_RELAY_TRUST_FORWARDED_FOR=true` **only** when nothing but your Caddy can reach the WebSocket port
      (in the compose file it is on the internal network only; with the systemd unit, keep **8443 closed** in the firewall).
- [ ] The rate limits per address (`registrationsPerIpPerMinute`, `connectsPerIpPerMinute`) left on.
- [ ] A memory limit (`MemoryMax=768M` / `memory: 512m`).

## TLS and names
- [ ] A DNS name with an A (and AAAA) record, the same name in the Caddyfile, port 80 reachable once so the
      certificate can be issued; Caddy renews it by itself.
- [ ] Test it: `curl -I https://your-relay/relay` answers (a WebSocket upgrade is refused without the right headers, but
      the TLS handshake and the name must work).
- [ ] Nodes use `"relays": ["https://your-relay"]`, never `http://` or `ws://` over the internet.

## Watching it
- [ ] `curl http://127.0.0.1:7701/healthz` is `ok`; `curl http://127.0.0.1:7701/metrics` shows connected nodes, sessions
      and bytes forwarded. Alert when the bytes forwarded per day approach your allowance.
- [ ] `docker compose logs relay` / `journalctl -u peernexus-relay` shows no stack traces; log lines hold node ids
      (public keys), never share keys or file names.
- [ ] A second relay on another provider, listed second under `relays`, so a node moves there when this one is
      stopped or unreachable. `docker stop` / `systemctl stop` first tells every node to reconnect elsewhere.

## Abuse
- [ ] You can see per-node throughput in the metrics. A node that misbehaves is limited by the caps above; a relay
      does not forward for anyone who cannot prove a PeerNexus NodeId, and answers "unavailable" the same way for
      unknown, offline and unwilling nodes, so it cannot be used to find out who is online.
- [ ] Decide who you give the address to. An open relay on the internet will be used by anyone who finds it.
