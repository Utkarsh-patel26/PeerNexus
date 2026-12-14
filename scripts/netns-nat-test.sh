#!/usr/bin/env bash
# Real-kernel NAT test for PeerNexus (Linux, root). Builds a small internet out of network namespaces and puts two
# hosts behind NAT routers whose rules are the kernel's own (iptables MASQUERADE), then checks:
#   phase nat        the NAT types behave as the emulator in the unit tests assumes (cone keeps one external port
#                    per source port, symmetric picks a new one per destination) and a UDP hole punch through them
#                    succeeds exactly where the emulator says it does;
#   phase peernexus  real PeerNexus processes (a relay, a sharing node, a receiving node) transfer a file through
#                    the same topologies and the receiver reports the path it used.
# Usage: sudo scripts/netns-nat-test.sh [--phase nat|peernexus|all] [--jar target/jtorrent-gui.jar] [--topology-only]
# Results are printed as "RESULT <case> PASS|FAIL <detail>" lines and, on CI, appended to $GITHUB_STEP_SUMMARY.
set -euo pipefail

PHASE=all
JAR=target/jtorrent-gui.jar
TOPOLOGY_ONLY=0
while [ $# -gt 0 ]; do
  case "$1" in
    --phase) PHASE="$2"; shift 2 ;;
    --jar) JAR="$2"; shift 2 ;;
    --topology-only) TOPOLOGY_ONLY=1; shift ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done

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
        if data.startswith(b"probe"):
            got = True
    except socket.timeout:
        pass
for _ in range(5):
    s.sendto(b"probe " + name.encode(), target)
print("OK" if got else "FAIL")
PY

start_echo() { ip netns exec pnx-relay python3 "$WORK/echo.py" 10.10.0.2 9000 9001 7700 & PIDS+=($!); sleep 0.5; }
start_echo

observe() { ip netns exec "$1" python3 "$WORK/observe.py" "$2" 10.10.0.2 9000 9001; }

if [ "$PHASE" = nat ] || [ "$PHASE" = all ]; then
  # --- how the kernel maps -------------------------------------------------------------------------------------
  nat_rules pnx-nata na-ext cone
  read -r p1 p2 <<<"$(observe pnx-a 6881)"
  if [ "${p1#*:}" = "${p2#*:}" ]; then result "kernel cone keeps one external port per source port" PASS "$p1 $p2"
  else result "kernel cone keeps one external port per source port" FAIL "$p1 $p2"; fi

  nat_rules pnx-nata na-ext symmetric
  different=0
  for i in 1 2 3 4 5; do
    read -r p1 p2 <<<"$(observe pnx-a $((6881 + i)))"
    [ "${p1#*:}" != "${p2#*:}" ] && different=1 && break
  done
  if [ "$different" -eq 1 ]; then result "kernel symmetric picks a new external port per destination" PASS "$p1 $p2"
  else result "kernel symmetric picks a new external port per destination" FAIL "$p1 $p2"; fi

  # --- a UDP punch through the kernel's NATs: the same table the emulator is checked against ---------------------
  punch_case() { # name kindA kindB expected(OK|FAIL)
    nat_rules pnx-nata na-ext "$2"; nat_rules pnx-natb nb-ext "$3"
    ip netns exec pnx-nata conntrack -F >/dev/null 2>&1 || true
    ip netns exec pnx-natb conntrack -F >/dev/null 2>&1 || true
    local d="$WORK/punch-$1"; mkdir -p "$d"
    ip netns exec pnx-a python3 "$WORK/punch.py" a 6881 10.10.0.2 7700 "$d" > "$d/a.out" &
    local pa=$!
    ip netns exec pnx-b python3 "$WORK/punch.py" b 6881 10.10.0.2 7700 "$d" > "$d/b.out" &
    local pb=$!
    wait "$pa" "$pb" || true
    local ra rb; ra=$(cat "$d/a.out"); rb=$(cat "$d/b.out")
    if [ "$ra" = "$4" ] && [ "$rb" = "$4" ]; then result "punch $1" PASS "a=$ra b=$rb"
    else result "punch $1" FAIL "expected $4 got a=$ra b=$rb"; fi
  }
  punch_case "cone and cone connect" cone cone OK
  punch_case "symmetric and symmetric fail" symmetric symmetric FAIL
fi

if [ "$PHASE" = peernexus ] || [ "$PHASE" = all ]; then
  if [ ! -f "$JAR" ]; then result "peernexus phase" FAIL "jar $JAR not found"; fi
  command -v java >/dev/null || result "peernexus phase" FAIL "java not found"
  # The sharing command-line interface arrives with N14; until then there is no process that can make a link, and
  # this phase reports that plainly instead of passing.
  if java -jar "$JAR" help 2>/dev/null | grep -q "^  share "; then
    echo "running the share/get cases"
    nat_rules pnx-nata na-ext cone; nat_rules pnx-natb nb-ext cone
    ip netns exec pnx-relay java -jar "$JAR" relay --bind 10.10.0.2 --tcp-port 7700 --udp-port 7700 --http-port 7701 \
      > "$WORK/relay.log" 2>&1 & PIDS+=($!)
    sleep 3
    echo "x" > /dev/null
    result "peernexus share and get" FAIL "the share/get driver for this phase is added with the CLI (N14)"
  else
    result "peernexus share and get" FAIL "no 'share' command in this build yet (N14)"
  fi
fi

echo "failures: $FAILURES"
[ "$FAILURES" -eq 0 ]
