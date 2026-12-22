#!/usr/bin/env python3
"""Start PeerNexus inside an existing dedicated Linux WireGuard network namespace."""
import ipaddress
import json
import os
from pathlib import Path
import subprocess
import sys


def inspect(*args):
    return json.loads(subprocess.check_output(["ip", "-j", *args], timeout=5))


def check_network(name, address):
    links = {link["ifname"]: link for link in inspect("-d", "link", "show")}
    if name == "lo" or set(links) != {"lo", name}:
        sys.exit("Expected only loopback and the selected VPN in a dedicated network namespace.")
    if links[name].get("linkinfo", {}).get("info_kind") != "wireguard":
        sys.exit("The selected interface must be WireGuard.")
    if any("UP" not in link["flags"] for link in links.values()):
        sys.exit("Bring up loopback and the VPN before starting PeerNexus.")
    if not any(info["local"] == address for link in inspect("-4", "addr", "show", "dev", name)
               for info in link["addr_info"]):
        sys.exit("The VPN does not own the requested IPv4 address.")
    routes = inspect("-4", "route", "show", "table", "main")
    if not any(r.get("dst") == "default" for r in routes) or any(r.get("dev") != name for r in routes):
        sys.exit("Restore the isolated VPN default route before starting PeerNexus.")


def main():
    if len(sys.argv) < 4:
        sys.exit("Usage: vpn-run.py INTERFACE IPV4 ENGINE.jar [engine arguments...]")
    if sys.platform != "linux" or os.geteuid() == 0:
        sys.exit("Run as an unprivileged Linux user inside the VPN namespace.")
    name, address, jar = sys.argv[1:4]
    try:
        address = str(ipaddress.IPv4Address(address))
        check_network(name, address)
    except (ValueError, KeyError, OSError, subprocess.SubprocessError):
        sys.exit("Cannot verify the VPN. Check iproute2, the namespace and the IPv4 address.")
    hosts = Path(__file__).resolve().with_name("vpn-hosts")
    if not hosts.is_file():
        sys.exit("Missing scripts/vpn-hosts.")
    env = dict(os.environ, PEERNEXUS_PEER_TCP_SOURCE=address, PEERNEXUS_PEER_TCP_INTERFACE=name,
               PEERNEXUS_REQUIRE_VPN_ROUTE="1", PEERNEXUS_SKIP_PROTOCOL_REGISTRATION="1")
    os.execvpe("java", ["java", "-Djdk.net.hosts.file=" + str(hosts), "-jar", jar, *sys.argv[4:]], env)


if __name__ == "__main__":
    main()
