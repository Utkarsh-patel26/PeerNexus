#!/usr/bin/env bash
# Real-kernel NAT test for PeerNexus (Linux, root). Builds a small internet out of network namespaces and puts two
# hosts behind NAT routers whose rules are the kernel's own (iptables MASQUERADE), then checks:
#   phase nat        the NAT types behave as the emulator in the unit tests assumes (cone keeps one external port
#                    per source port, symmetric picks a new one per destination) and a UDP hole punch through them
#                    succeeds exactly where the emulator says it does;
#   phase peernexus  real PeerNexus processes (a relay, a sharing node, a receiving node) transfer a file through
#                    the same topologies and the receiver reports the path it used.
# Usage: sudo scripts/netns-nat-test.sh [--phase nat|peernexus|all] [--jar target/peernexus.jar] [--topology-only]
# Results are printed as "RESULT <case> PASS|FAIL <detail>" lines and, on CI, appended to $GITHUB_STEP_SUMMARY.
set -euo pipefail

PHASE=all
JAR=target/peernexus.jar
TOPOLOGY_ONLY=0
while [ $# -gt 0 ]; do
  case "$1" in
    --phase) PHASE="$2"; shift 2 ;;
    --jar) JAR="$2"; shift 2 ;;
    --topology-only) TOPOLOGY_ONLY=1; shift ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
case "$PHASE" in
  nat|peernexus|all) ;;
  *) echo "unknown phase $PHASE" >&2; exit 2 ;;
esac

if [ "$(id -u)" -ne 0 ]; then echo "run as root (network namespaces)" >&2; exit 2; fi
for tool in ip python3; do command -v "$tool" >/dev/null || { echo "missing $tool" >&2; exit 2; }; done
if [ "$TOPOLOGY_ONLY" -eq 0 ]; then command -v iptables >/dev/null || { echo "missing iptables" >&2; exit 2; }; fi

WORK=$(mktemp -d)
FAILURES=0
SUMMARY="${GITHUB_STEP_SUMMARY:-/dev/null}"
NS="pnx-inet pnx-relay pnx-nata pnx-natb pnx-a pnx-b"
PIDS=()

cleanup() {
  for pid in "${PIDS[@]:-}"; do [ -n "$pid" ] && kill "$pid" 2>/dev/null || true; done
  for ns in $NS; do ip netns del "$ns" 2>/dev/null || true; done
  rm -rf "$WORK"
}
trap cleanup EXIT INT TERM

result() { # name PASS|FAIL detail
  echo "RESULT $1 $2 $3"
  echo "| $1 | $2 | $3 |" >> "$SUMMARY"
  if [ "$2" != PASS ]; then FAILURES=$((FAILURES + 1)); fi
}

link() { # nsA ifA addrA nsB ifB addrB
  ip link add "$2" netns "$1" type veth peer name "$5" netns "$4"
  ip -n "$1" addr add "$3" dev "$2"; ip -n "$1" link set "$2" up
  ip -n "$4" addr add "$6" dev "$5"; ip -n "$4" link set "$5" up
}

build_topology() {
  for ns in $NS; do ip netns add "$ns"; ip -n "$ns" link set lo up; done
  # the internet router in the middle, the relay's host, and two NAT routers each with one host behind
  link pnx-inet i-relay 10.10.0.1/24 pnx-relay r-inet 10.10.0.2/24
  link pnx-inet i-nata 10.10.1.1/24 pnx-nata na-ext 10.10.1.2/24
  link pnx-inet i-natb 10.10.2.1/24 pnx-natb nb-ext 10.10.2.2/24
  link pnx-nata na-int 192.168.1.1/24 pnx-a a-eth 192.168.1.2/24
  link pnx-natb nb-int 192.168.2.1/24 pnx-b b-eth 192.168.2.2/24
  ip netns exec pnx-inet sysctl -qw net.ipv4.ip_forward=1
  ip netns exec pnx-nata sysctl -qw net.ipv4.ip_forward=1
  ip netns exec pnx-natb sysctl -qw net.ipv4.ip_forward=1
  ip -n pnx-relay route add default via 10.10.0.1
  ip -n pnx-nata route add default via 10.10.1.1
  ip -n pnx-natb route add default via 10.10.2.1
  ip -n pnx-a route add default via 192.168.1.1
  ip -n pnx-b route add default via 192.168.2.1
  # the internet router knows the NAT routers' external addresses only: the private ranges are not routed
}

nat_rules() { # ns externalIf kind(cone|symmetric)
  local ns=$1 ext=$2 kind=$3
  ip netns exec "$ns" iptables -t nat -F
  ip netns exec "$ns" iptables -F FORWARD
  ip netns exec "$ns" iptables -P FORWARD ACCEPT
  if [ "$kind" = symmetric ]; then
    ip netns exec "$ns" iptables -t nat -A POSTROUTING -o "$ext" -j MASQUERADE --random-fully
  else
    ip netns exec "$ns" iptables -t nat -A POSTROUTING -o "$ext" -j MASQUERADE
  fi
}

build_topology
echo "| case | result | detail |" >> "$SUMMARY"; echo "|---|---|---|" >> "$SUMMARY"

# the plumbing itself: every host reaches the relay's address through its router
for pair in "pnx-relay 10.10.1.2" "pnx-relay 10.10.2.2"; do
  set -- $pair
  if ip netns exec "$1" ping -c 1 -W 2 "$2" >/dev/null 2>&1; then result "topology $1->$2" PASS reachable
  else result "topology $1->$2" FAIL unreachable; fi
done
if [ "$TOPOLOGY_ONLY" -eq 1 ]; then
  [ "$FAILURES" -eq 0 ] && exit 0 || exit 1
fi

# Unsolicited inbound UDP belongs to neither private host. Drop it before local delivery can confirm a router-side
# conntrack entry for the same tuple a private host will use for its outbound mapping. Forwarded replies are unaffected.
ip netns exec pnx-nata iptables -A INPUT -i na-ext -p udp -m conntrack --ctstate NEW -j DROP
ip netns exec pnx-natb iptables -A INPUT -i nb-ext -p udp -m conntrack --ctstate NEW -j DROP

# ---------------------------------------------------------------------------------------------------------------
# Python helpers: an echo server that says which address a datagram came from, and a punching peer.
# ---------------------------------------------------------------------------------------------------------------
cat > "$WORK/echo.py" <<'PY'
import socket, sys
ports = [int(p) for p in sys.argv[2:]]
socks = []
for p in ports:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind((sys.argv[1], p))
    socks.append(s)
import select
while True:
    ready, _, _ = select.select(socks, [], [])
    for s in ready:
        data, addr = s.recvfrom(64)
        s.sendto(("%s:%d" % addr).encode(), addr)
PY
cat > "$WORK/observe.py" <<'PY'
import socket, sys
# usage: observe.py <local port> <server ip> <port>...   prints the external address each server saw
local = int(sys.argv[1]); ip = sys.argv[2]
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("0.0.0.0", local)); s.settimeout(3)
seen = []
for p in sys.argv[3:]:
    s.sendto(b"who", (ip, int(p)))
    seen.append(s.recvfrom(64)[0].decode())
print(" ".join(seen))
PY
cat > "$WORK/punch.py" <<'PY'
import socket, sys, time, os
# usage: punch.py <name> <local port> <relay ip> <relay port> <dir>
# learns its external address from the relay's echo, publishes it in <dir>, reads the other side's, then both send
# probes for a few seconds; success means a probe from the other side arrived.
name, local, relay, rport, d = sys.argv[1], int(sys.argv[2]), sys.argv[3], int(sys.argv[4]), sys.argv[5]
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("0.0.0.0", local)); s.settimeout(0.1)
s.sendto(b"who", (relay, rport))
mine = None
for _ in range(30):
    try:
        mine = s.recvfrom(64)[0].decode(); break
    except socket.timeout:
        s.sendto(b"who", (relay, rport))
open(os.path.join(d, name + ".addr"), "w").write(mine or "")
other = "b" if name == "a" else "a"
path = os.path.join(d, other + ".addr")
for _ in range(100):
    if os.path.exists(path) and open(path).read():
        break
    time.sleep(0.1)
host, port = open(path).read().split(":")
target = (host, int(port))
deadline = time.time() + 5
got = False
while time.time() < deadline and not got:
    s.sendto(("probe " + name).encode(), target)
    try:
        data, addr = s.recvfrom(64)
        if addr == target and data == ("probe " + other).encode():
            got = True
    except socket.timeout:
        pass
for _ in range(5):
    s.sendto(b"probe " + name.encode(), target)
print("OK" if got else "FAIL")
PY

observe() { ip netns exec "$1" python3 "$WORK/observe.py" "$2" 10.10.0.2 9000 9001; }

if [ "$PHASE" = nat ] || [ "$PHASE" = all ]; then
  ip netns exec pnx-relay python3 "$WORK/echo.py" 10.10.0.2 9000 9001 7700 &
  echo_pid=$!
  PIDS+=("$echo_pid")
  sleep 0.5
  # --- how the kernel maps -------------------------------------------------------------------------------------
  nat_rules pnx-nata na-ext cone
  read -r p1 p2 <<<"$(observe pnx-a 6881)"
  if [[ "$p1" == 10.10.1.2:* && "$p2" == "$p1" ]]; then result "kernel cone keeps one external port per source port" PASS "$p1 $p2"
  else result "kernel cone keeps one external port per source port" FAIL "$p1 $p2"; fi

  nat_rules pnx-nata na-ext symmetric
  different=0
  for i in 1 2 3 4 5; do
    read -r p1 p2 <<<"$(observe pnx-a $((6881 + i)))"
    [[ "$p1" == 10.10.1.2:* && "$p2" == 10.10.1.2:* && "$p1" != "$p2" ]] && different=1 && break
  done
  if [ "$different" -eq 1 ]; then result "kernel symmetric picks a new external port per destination" PASS "$p1 $p2"
  else result "kernel symmetric picks a new external port per destination" FAIL "$p1 $p2"; fi

  # --- a UDP punch through the kernel's NATs: the same table the emulator is checked against ---------------------
  punch_case() { # name kindA kindB expected(OK|FAIL) localPort
    nat_rules pnx-nata na-ext "$2"; nat_rules pnx-natb nb-ext "$3"
    local d="$WORK/punch-$1"; mkdir -p "$d"
    ip netns exec pnx-a python3 "$WORK/punch.py" a "$5" 10.10.0.2 7700 "$d" > "$d/a.out" &
    local pa=$!
    ip netns exec pnx-b python3 "$WORK/punch.py" b "$5" 10.10.0.2 7700 "$d" > "$d/b.out" &
    local pb=$!
    wait "$pa" "$pb" || true
    local ra rb; ra=$(cat "$d/a.out"); rb=$(cat "$d/b.out")
    if [ "$ra" = "$4" ] && [ "$rb" = "$4" ]; then result "punch $1" PASS "a=$ra b=$rb"
    else result "punch $1" FAIL "expected $4 got a=$ra b=$rb, observed $(cat "$d/a.addr") and $(cat "$d/b.addr")"; fi
  }
  punch_case "cone and cone connect" cone cone OK 16881
  punch_case "symmetric and symmetric fail" symmetric symmetric FAIL 16882
  kill "$echo_pid" 2>/dev/null || true
  wait "$echo_pid" 2>/dev/null || true
  unset 'PIDS[0]'
fi

if [ "$PHASE" = peernexus ] || [ "$PHASE" = all ]; then
  if [ ! -f "$JAR" ] || ! command -v java >/dev/null; then
    result "peernexus share and get" FAIL "Java and a built PeerNexus jar are required"
    exit 1
  fi
  ip netns exec pnx-relay java -jar "$JAR" relay --bind 10.10.0.2 --tcp-port 7700 --udp-port 7700 \
    --http-port 7701 --ws-port 7702 > "$WORK/relay.log" 2>&1 & PIDS+=($!)
  if ! timeout 30 ip netns exec pnx-b python3 -c '
import socket, time
while True:
    try:
        with socket.create_connection(("10.10.0.2", 7702), timeout=0.5):
            break
    except OSError:
        time.sleep(0.1)
'; then
    tail -20 "$WORK/relay.log"
    result "peernexus share and get" FAIL "local relay did not start"
    exit 1
  fi

  share_case() { # name kind senderPort receiverPort
    local kind="$2" case_dir="$WORK/share-$2" link path sender_pid
    nat_rules pnx-nata na-ext "$kind"; nat_rules pnx-natb nb-ext "$kind"
    mkdir -p "$case_dir/sender" "$case_dir/receiver" "$case_dir/out"
    python3 - "$case_dir" "$3" "$4" <<'PY'
import json, pathlib, random, sys
directory = pathlib.Path(sys.argv[1])
(directory / "fixture.bin").write_bytes(random.Random(42).randbytes(2 * 1024 * 1024))
for node, port in zip(("sender", "receiver"), sys.argv[2:], strict=True):
    node_dir = directory / node
    (node_dir / "config.json").write_text(json.dumps(dict(
        port=int(port), dhtEnabled=False, upnpEnabled=False, lsdEnabled=False,
        pexEnabled=False, relays=["http://10.10.0.2:7702"], stateDirectory=str(node_dir / "state"))))
PY
    ip netns exec pnx-a env "PEERNEXUS_DATA_DIR=$case_dir/sender" java -jar "$JAR" share --private \
      -c "$case_dir/sender/config.json" "$case_dir/fixture.bin" > "$case_dir/sender.log" 2>&1 &
    sender_pid=$!; PIDS+=("$sender_pid")
    link=""
    for _ in $(seq 1 120); do
      link=$(grep -aEom1 'peernexus://s/[^[:space:]]+' "$case_dir/sender.log" | head -1 || true)
      if [ -n "$link" ] || ! kill -0 "$sender_pid" 2>/dev/null; then break; fi
      sleep 0.25
    done
    if [[ "$link" == *'&r='* ]] && timeout 120 ip netns exec pnx-b env "PEERNEXUS_DATA_DIR=$case_dir/receiver" \
        java -jar "$JAR" get -c "$case_dir/receiver/config.json" "$link" "$case_dir/out" \
        > "$case_dir/receiver.log" 2>&1 && cmp -s "$case_dir/fixture.bin" "$case_dir/out/fixture.bin"; then
      path=$(grep -aoE 'Connected to the sender via [[:alpha:] ]+' "$case_dir/receiver.log" | sort -u | paste -sd, - || true)
      result "$1" PASS "verified bytes; ${path:-path not reported}"
    else
      result "$1" FAIL "the private share was not received byte for byte"
      for log in "$case_dir/sender.log" "$case_dir/receiver.log"; do
        if [ -f "$log" ]; then
          tail -16 "$log" | sed -E 's@peernexus://[^[:space:]]+@[share link]@g'
        fi
      done
    fi
    kill "$sender_pid" 2>/dev/null || true
    wait "$sender_pid" 2>/dev/null || true
    unset 'PIDS[-1]'
  }
  share_case "peernexus share and get through cone routers" cone 17881 17882
  share_case "peernexus share and get through symmetric routers" symmetric 17883 17884
fi

echo "failures: $FAILURES"
[ "$FAILURES" -eq 0 ]
