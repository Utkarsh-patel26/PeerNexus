#!/usr/bin/env bash
# Network namespaces for the tests of slow links and pulled cables: every "computer" lives in its own namespace and is joined
# by a virtual cable (a veth pair) to a bridge in the main namespace, where the servers (the call server, the relay) run.
# Linux only, needs root (ip, tc with the netem module).
#
#   netns.sh up ada bea cy          the namespaces, the bridges, the cables (ada is 10.200.0.11, bea .12, cy .13)
#   netns.sh shape cy 700kbit 60 1  the cable of cy is slow: rate, one-way delay in ms, loss in percent (each way)
#   netns.sh unshape cy             the cable is as fast as it was
#   netns.sh unplug cy              the cable is pulled (the other end sees the link go down)
#   netns.sh plug cy                ... and put back
#   netns.sh down                   remove everything this script made
#
# Two networks: "wan" 10.200.0.0/24 (the main namespace is 10.200.0.1: it is where the servers listen, and the cables of
# this network are the ones to slow down and pull) and "mgmt" 10.201.0.0/24 (the main namespace is 10.201.0.1, the test
# talks to the programs in the namespaces over it, and it is never shaped or pulled).
set -euo pipefail

STATE=/run/peernexus-netns
cmd=${1:-}
shift || true

index_of() { # the number of a namespace, from the state file
  grep -n -x "$1" "$STATE" | head -1 | cut -d: -f1
}

case "$cmd" in
  up)
    [ "$(id -u)" = 0 ] || { echo "netns.sh needs root" >&2; exit 1; }
    : > "$STATE"
    ip link add pnwan type bridge && ip addr add 10.200.0.1/24 dev pnwan && ip link set pnwan up
    ip link add pnmgmt type bridge && ip addr add 10.201.0.1/24 dev pnmgmt && ip link set pnmgmt up
    # traffic across a bridge must not go through the firewall rules a container runtime may have set up
    sysctl -q -w net.bridge.bridge-nf-call-iptables=0 net.bridge.bridge-nf-call-ip6tables=0 2>/dev/null || true
    i=0
    for name in "$@"; do
      i=$((i + 1))
      echo "$name" >> "$STATE"
      ns="pn-$name"
      ip netns add "$ns"
      ip -n "$ns" link set lo up
      for net in wan mgmt; do
        if [ $net = wan ]; then host_if="pnw$i"; ns_if=eth0; bridge=pnwan; addr="10.200.0.$((10 + i))/24"
        else host_if="pnm$i"; ns_if=eth1; bridge=pnmgmt; addr="10.201.0.$((10 + i))/24"; fi
        ip link add "$host_if" type veth peer name "$ns_if" netns "$ns"
        ip link set "$host_if" master "$bridge" up
        ip -n "$ns" addr add "$addr" dev "$ns_if"
        ip -n "$ns" link set "$ns_if" up
      done
      echo "$name: wan 10.200.0.$((10 + i)), mgmt 10.201.0.$((10 + i))"
    done
    ;;
  shape)
    name=$1; rate=$2; delay=${3:-0}; loss=${4:-0}
    i=$(index_of "$name")
    # toward the computer (the cable's end in the main namespace) and from it (its end inside)
    tc qdisc replace dev "pnw$i" root netem delay "${delay}ms" loss "${loss}%" rate "$rate" limit 40
    ip netns exec "pn-$name" tc qdisc replace dev eth0 root netem delay "${delay}ms" loss "${loss}%" rate "$rate" limit 40
    ;;
  unshape)
    name=$1
    i=$(index_of "$name")
    tc qdisc del dev "pnw$i" root 2>/dev/null || true
    ip netns exec "pn-$name" tc qdisc del dev eth0 root 2>/dev/null || true
    ;;
  unplug) ip link set "pnw$(index_of "$1")" down ;;
  plug) ip link set "pnw$(index_of "$1")" up ;;
  down)
    if [ -f "$STATE" ]; then
      while read -r name; do ip netns del "pn-$name" 2>/dev/null || true; done < "$STATE"
      i=0
      while read -r _; do i=$((i + 1)); ip link del "pnw$i" 2>/dev/null || true; ip link del "pnm$i" 2>/dev/null || true; done < "$STATE"
      rm -f "$STATE"
    fi
    ip link del pnwan 2>/dev/null || true
    ip link del pnmgmt 2>/dev/null || true
    ;;
  *) echo "usage: netns.sh up NAME... | shape NAME RATE DELAY_MS LOSS_PERCENT | unshape NAME | unplug NAME | plug NAME | down" >&2; exit 2 ;;
esac
