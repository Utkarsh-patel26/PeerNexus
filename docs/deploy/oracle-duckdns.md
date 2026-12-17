# A free relay: Oracle Cloud Always Free + DuckDNS + Caddy

What you end up with: a relay (for people behind firewalls), a TURN server and a LiveKit call server (for calls and watch
parties with more than a few people), all behind HTTPS with a certificate that renews itself. It costs nothing: Oracle's
"Always Free" Ampere (ARM) VM, a free DuckDNS name, and Let's Encrypt. About 30 minutes, most of it waiting.

Oracle's free tier may ask for a credit card to check who you are; it does not charge it while you stay on Always Free
resources. Pick a "home region" carefully: it cannot be changed, and the free ARM machines are sometimes all taken in a
busy region (try again later, or another availability domain).

## 1. A DuckDNS name

1. Go to <https://www.duckdns.org> and sign in (with GitHub, Google, etc.).
2. In "domains" type a name, e.g. `myrelay`, and press **add domain**. You now own `myrelay.duckdns.org` and, with no extra
   setup, every name under it such as `sfu.myrelay.duckdns.org` (the call server uses that one).
3. Copy your **token** from the top of the page. Keep it private.

You do not need to enter an IP address: the install script (step 4) keeps it up to date from the VM.

## 2. The VM

1. Sign up at <https://www.oracle.com/cloud/free/>, then open the console and choose **Compute → Instances → Create instance**.
2. **Image and shape → Edit**: image **Canonical Ubuntu 24.04** (or 22.04); shape **Ampere → VM.Standard.A1.Flex** with **2 OCPUs
   and 12 GB** memory (the relay needs far less, LiveKit likes 2 cores; the free allowance is 4 OCPUs and 24 GB in total).
3. **Networking**: keep the default virtual cloud network and public subnet, and leave **Assign a public IPv4 address** on.
4. **Add SSH keys**: choose "Generate a key pair for me" and download the private key (or paste your own public key).
5. **Create**. In a minute the instance is *Running*; copy its **Public IP address**.
6. In DuckDNS put that address in the `current ip` box of your domain and press **update ip** (once; the script keeps it fresh later).

## 3. Open the ports, twice

Oracle has two firewalls: the **security list** of the network (this step) and the **iptables** rules inside the machine
(the script does these for you).

1. On the instance page click the **subnet** link (under *Primary VNIC*), then the **Default Security List**, then **Add Ingress Rules**.
2. Add these rules, each with *Source CIDR* `0.0.0.0/0`, *IP Protocol* as shown, *Destination port range* as shown:

   | Protocol | Port(s) | What for |
   |---|---|---|
   | TCP | 80 | Let's Encrypt (the certificate challenge) |
   | TCP | 443 | HTTPS and the WebSocket nodes connect with |
   | TCP and UDP | 7700 | plain relay connection and hole punching (optional but useful) |
   | TCP and UDP | 3478 | TURN |
   | TCP | 5349 | TURN over TLS |
   | UDP | 49152-49252 | TURN media |
   | TCP | 7881 | LiveKit media over TCP |
   | UDP | 7882 | LiveKit media |

   Do **not** open 7701 (metrics) or 7880 (Caddy is the only thing that talks to LiveKit).

## 4. Run the installer

1. Connect: `ssh -i <your-private-key> ubuntu@<the public IP>` (on Windows, PowerShell has `ssh`).
2. Get the code and run the script:

   ```bash
   sudo apt-get update && sudo apt-get install -y git
   git clone https://github.com/Utkarsh-patel26/PeerNexus.git
   cd PeerNexus
   bash deploy/relay/install.sh
   ```

   It asks for the relay's name (`myrelay.duckdns.org`), the call server's name (it suggests `sfu.myrelay.duckdns.org`, just press
   Enter) and an e-mail address (Let's Encrypt writes only if a certificate is about to expire). For no questions at all:

   ```bash
   bash deploy/relay/install.sh --domain myrelay.duckdns.org --email me@example.org \
       --duckdns-token <your token> --yes
   ```

   With the token, a cron job (`/etc/cron.d/peernexus-duckdns`) tells DuckDNS this machine's address every 5 minutes, so a
   changed address cannot take the relay offline.

3. What it does, in order: installs Docker; opens the ports in iptables (and saves them, so they survive a reboot); makes the
   secrets once (`deploy/relay/generated/env`, readable by you only); writes the Caddyfile; builds the relay image from this
   repository (the first time about 5 minutes on the free ARM machine) and starts relay, coturn, LiveKit and Caddy; and
   checks that the relay answers and that `https://<your name>` has a working certificate.
4. It is safe to run again (after `git pull` to update, or to change the name): the secrets are kept, nothing that is right is
   changed.

## 5. Check it

```bash
curl -i https://myrelay.duckdns.org/turn/check          # 400 "not a room id": the relay answers through HTTPS
docker compose -f deploy/relay/docker-compose.yml ps    # relay, caddy, coturn, livekit all "running" (or "healthy")
curl -s http://127.0.0.1:7701/healthz                   # ok (from the VM itself; 7701 is not open to the world)
```

If the certificate is not issued: the name must resolve to the VM's public IP (`nslookup myrelay.duckdns.org`), and 80 and 443
must be open in **both** firewalls. `docker compose -f deploy/relay/docker-compose.yml logs caddy` says what Let's Encrypt
answered. Let's Encrypt allows only a few attempts per hour: wait before trying again rather than restarting in a loop.

## 6. Use it

On every PeerNexus node that should use the relay, in `config.json`:

```json
{ "relays": ["https://myrelay.duckdns.org"] }
```

(The desktop app: Settings → Relay.) Make a room: the invite link is then `https://myrelay.duckdns.org/r/...`.

The relay's own limits (bandwidth per node and in total) are in `deploy/relay/relay.env`; copy `relay.env.example` to it, change what
you want, and run the script again. Oracle's free tier includes 10 TB of outbound traffic a month; the defaults (25 Mbit/s a node,
100 Mbit/s in all) cannot get near it in a normal month, but lower them if you share the link widely.

## Keeping it healthy

* **Updates:** `cd PeerNexus && git pull && bash deploy/relay/install.sh`.
* **Reboots:** every service restarts by itself (`restart: unless-stopped`), and the iptables rules are saved.
* **Idle machines:** Oracle may reclaim an Always Free instance that stays almost completely idle for a week (CPU, network and
  memory all below the limits they publish). A relay with traffic is not idle; a private one nobody uses might be. A weekly
  `curl https://myrelay.duckdns.org/turn/check` from any machine does not count as load, so if this matters, upgrade the account to
  "Pay As You Go" (you are still charged nothing for Always Free shapes) which removes the reclaiming.
* **What is public:** only 80, 443, 7700, 3478, 5349, 49152-49252, 7881 and 7882. The relay cannot read what passes through it
  (everything between nodes is encrypted end to end); `deploy/relay/HARDENING.md` lists what is locked down in the containers.
