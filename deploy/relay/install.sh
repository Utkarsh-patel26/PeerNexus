#!/usr/bin/env bash
# One-command setup of a PeerNexus relay (relay + coturn + LiveKit + Caddy with Let's Encrypt) on a fresh Ubuntu 22.04 / 24.04
# machine, for example an Oracle Cloud Always Free Ampere VM. Run it from a checkout of this repository, as a user who may sudo:
#
#   git clone <the repository> && cd PeerNexus && bash deploy/relay/install.sh
#
# It asks for the relay's DNS name and an e-mail address for Let's Encrypt (or take them as options, for no questions:
#   --domain relay.example.org --sfu-domain sfu.example.org --email me@example.org [--duckdns-token TOKEN] --yes)
# and then: installs Docker, opens the ports in the machine's own firewall (the cloud provider's firewall is separate: see
# docs/deploy/oracle-duckdns.md), keeps your DuckDNS name pointing at the machine (when you give the token), makes the
# secrets once, writes the Caddyfile, and starts everything. Run again at any time: it changes nothing that is already right
# (the secrets are kept, a name or an option you give again replaces the old one) and ends by checking that it all answers.
#
# For tests, PEERNEXUS_INSTALL_SKIP lists steps to leave out: docker, firewall, cron, compose, checks (comma separated).
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
generated="$here/generated"
skip=",${PEERNEXUS_INSTALL_SKIP:-},"
skipped() { [[ "$skip" == *",$1,"* ]]; }
say() { printf '\n==> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

domain="" sfu="" email="" token="" assume_yes=0
while [ $# -gt 0 ]; do
  case "$1" in
    --domain) domain="${2:?--domain needs a value}"; shift 2 ;;
    --sfu-domain) sfu="${2:?--sfu-domain needs a value}"; shift 2 ;;
    --email) email="${2:?--email needs a value}"; shift 2 ;;
    --duckdns-token) token="${2:?--duckdns-token needs a value}"; shift 2 ;;
    --yes|-y) assume_yes=1; shift ;;
    -h|--help) sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown option $1 (see --help)" ;;
  esac
done

mkdir -p "$generated"
chmod 700 "$generated"
saved="$generated/answers"
# what was given last time is the default this time
if [ -f "$saved" ]; then
  # shellcheck disable=SC1090
  . "$saved"
  : "${domain:=${SAVED_DOMAIN:-}}" "${sfu:=${SAVED_SFU:-}}" "${email:=${SAVED_EMAIL:-}}"
fi
ask() { # name prompt default
  local value
  if [ "$assume_yes" = 1 ] || [ ! -t 0 ]; then
    printf '%s' "$3"
    return
  fi
  read -r -p "$2${3:+ [$3]}: " value
  printf '%s' "${value:-$3}"
}
domain="$(ask domain "The relay's DNS name (an A record must point at this machine), e.g. myrelay.duckdns.org" "$domain")"
[ -n "$domain" ] || die "give the relay's DNS name (--domain)"
sfu="$(ask sfu "The call server's DNS name (a second name for this machine)" "${sfu:-sfu.$domain}")"
email="$(ask email "An e-mail address for Let's Encrypt (expiry warnings only)" "$email")"
[ -n "$email" ] || die "give an e-mail address (--email)"
case "$domain$sfu$email" in *[[:space:]\"\'\\\`\$\{\}]*) die "the names and the address must not contain spaces or quotes" ;; esac
[[ "$domain" =~ ^[A-Za-z0-9.-]+$ && "$sfu" =~ ^[A-Za-z0-9.-]+$ ]] || die "a DNS name has letters, digits, dots and dashes only"
[[ "$email" =~ ^[^@]+@[^@]+$ ]] || die "that is not an e-mail address"
{
  printf 'SAVED_DOMAIN=%q\nSAVED_SFU=%q\nSAVED_EMAIL=%q\n' "$domain" "$sfu" "$email"
} > "$saved"
chmod 600 "$saved"

sudo_cmd=""
if [ "$(id -u)" -ne 0 ]; then sudo_cmd="sudo"; fi

# ---- Docker -------------------------------------------------------------------------------------------------------------
if ! skipped docker; then
  if ! command -v docker >/dev/null 2>&1 || ! docker compose version >/dev/null 2>&1; then
    say "Installing Docker (from Docker's own apt repository)"
    $sudo_cmd apt-get update -y
    $sudo_cmd apt-get install -y ca-certificates curl gnupg git
    $sudo_cmd install -m 0755 -d /etc/apt/keyrings
    $sudo_cmd curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
    $sudo_cmd chmod a+r /etc/apt/keyrings/docker.asc
    arch="$(dpkg --print-architecture)"
    codename="$(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}")"
    echo "deb [arch=$arch signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $codename stable" \
      | $sudo_cmd tee /etc/apt/sources.list.d/docker.list >/dev/null
    $sudo_cmd apt-get update -y
    $sudo_cmd apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
    $sudo_cmd systemctl enable --now docker
  else
    say "Docker is already installed"
  fi
fi

# ---- the machine's own firewall (iptables; Oracle's Ubuntu images ship rules that reject everything but ssh) ---------------
open_port() { # protocol port-or-range
  local proto="$1" port="$2"
  if ! $sudo_cmd iptables -C INPUT -p "$proto" --dport "$port" -j ACCEPT 2>/dev/null; then
    # before the REJECT rule that the images put at the end of the chain
    $sudo_cmd iptables -I INPUT 1 -p "$proto" --dport "$port" -j ACCEPT
  fi
}
if ! skipped firewall; then
  say "Opening the ports in the machine's firewall"
  for spec in tcp:80 tcp:443 tcp:7700 udp:7700 tcp:3478 udp:3478 tcp:5349 udp:49152:49252 tcp:7881 udp:7882; do
    proto="${spec%%:*}"; port="${spec#*:}"; port="${port/:/-}"
    if [ "$proto" = udp ] && [[ "$port" == *-* ]]; then
      if ! $sudo_cmd iptables -C INPUT -p udp --dport "${port/-/:}" -j ACCEPT 2>/dev/null; then
        $sudo_cmd iptables -I INPUT 1 -p udp --dport "${port/-/:}" -j ACCEPT
      fi
    else
      open_port "$proto" "$port"
    fi
  done
  if command -v netfilter-persistent >/dev/null 2>&1 || $sudo_cmd env DEBIAN_FRONTEND=noninteractive apt-get install -y iptables-persistent; then
    $sudo_cmd netfilter-persistent save >/dev/null
  fi
fi

# ---- DuckDNS: keep the names pointing at this machine -----------------------------------------------------------------------
if [ -n "$token" ]; then
  say "Setting up the DuckDNS update (every 5 minutes)"
  names=""
  for full in "$domain" "$sfu"; do
    case "$full" in
      *.duckdns.org)
        base="${full%.duckdns.org}"; base="${base##*.}"   # sfu.myrelay.duckdns.org belongs to the DuckDNS name "myrelay"
        case ",$names," in *",$base,"*) ;; *) names="${names:+$names,}$base" ;; esac ;;
    esac
  done
  [ -n "$names" ] || die "--duckdns-token was given but neither name ends in .duckdns.org"
  printf '%s\n' "$token" > "$generated/duckdns.token"
  chmod 600 "$generated/duckdns.token"
  cat > "$generated/duckdns-update.sh" <<SH
#!/usr/bin/env bash
# updates DuckDNS with this machine's address (made by install.sh)
curl -fsS --max-time 20 -o /dev/null "https://www.duckdns.org/update?domains=$names&token=\$(cat "$generated/duckdns.token")&ip="
SH
  chmod 700 "$generated/duckdns-update.sh"
  if ! skipped cron; then
    echo "*/5 * * * * $(id -un) $generated/duckdns-update.sh >/dev/null 2>&1" | $sudo_cmd tee /etc/cron.d/peernexus-duckdns >/dev/null
    $sudo_cmd chmod 644 /etc/cron.d/peernexus-duckdns
    "$generated/duckdns-update.sh" || echo "(the first DuckDNS update did not answer; the cron job will try again)"
  fi
fi

# ---- the secrets (made once, kept) -----------------------------------------------------------------------------------------
say "Writing the configuration in $generated"
secret() { # name: keep what is there, make one otherwise
  local file="$generated/env" value=""
  [ -f "$file" ] && value="$(sed -n "s/^$1=//p" "$file" | head -1)"
  if [ -z "$value" ]; then value="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"; fi
  printf '%s' "$value"
}
turn_secret="$(secret TURN_SECRET)"
livekit_secret="$(secret LIVEKIT_SECRET)"
umask 077
cat > "$generated/env" <<ENV
TURN_SECRET=$turn_secret
TURN_HOST=$domain
LIVEKIT_SECRET=$livekit_secret
LIVEKIT_HOST=$sfu
ENV
umask 022

cat > "$generated/Caddyfile" <<CADDY
# made by install.sh: Caddy gets and renews the certificates for both names by itself
{
    email $email
}

$domain {
    reverse_proxy /relay relay:8443
    # call credentials for a room (TURN) and a token for the call server (LiveKit): only these paths, not /metrics
    reverse_proxy /turn/* relay:7701
    reverse_proxy /livekit/* relay:7701
    # the page a browser opens from a room link, and its files
    reverse_proxy /r/* relay:7701
    reverse_proxy /guest/* relay:7701
}

$sfu {
    reverse_proxy host.docker.internal:7880
}
CADDY

cat > "$generated/docker-compose.install.yml" <<COMPOSE
# made by install.sh: Caddy's file with the names, and a way for Caddy to reach LiveKit (which runs on the host's network)
services:
  caddy:
    volumes:
      - ./generated/Caddyfile:/etc/caddy/Caddyfile:ro
    extra_hosts:
      - "host.docker.internal:host-gateway"
COMPOSE

compose=(docker compose --project-directory "$here" --env-file "$generated/env"
  -f "$here/docker-compose.yml" -f "$here/docker-compose.turn.yml" -f "$here/docker-compose.livekit.yml"
  -f "$generated/docker-compose.install.yml")

# ---- start --------------------------------------------------------------------------------------------------------------------
if ! skipped compose; then
  say "Building and starting the relay, TURN, LiveKit and Caddy (the first build takes a few minutes)"
  $sudo_cmd "${compose[@]}" up -d --build
fi

# ---- check ------------------------------------------------------------------------------------------------------------------
if ! skipped checks; then
  say "Checking"
  ok=1
  for try in $(seq 1 30); do
    if curl -fsS --max-time 5 http://127.0.0.1:7701/healthz >/dev/null 2>&1; then break; fi
    sleep 2
    [ "$try" = 30 ] && { echo "the relay did not answer on its health port"; ok=0; }
  done
  [ "$ok" = 1 ] && echo "relay health: ok"
  # through Caddy, with the real certificate: this is what a node does (a room id that is not one gets a 400 from the relay)
  answer="$(curl -sS --max-time 30 -o /dev/null -w '%{http_code}' "https://$domain/turn/check" 2>&1 || true)"
  case "$answer" in
    200|400) echo "https://$domain answers (HTTP $answer): the certificate and the proxy work" ;;
    *) echo "https://$domain did not answer as expected (got: $answer). Is the DNS name pointing at this machine and are 80 and 443 open in the cloud firewall too? Caddy's log: docker compose logs caddy"; ok=0 ;;
  esac
  [ "$ok" = 1 ] || exit 1
fi

cat <<DONE

Done. Put this in the config of every PeerNexus node that should use this relay (config.json):

    "relays": ["https://$domain"]

The relay's secrets are in $generated/env (keep it private). To update later: git pull, then run this script again.
DONE
