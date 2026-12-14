package com.example.jtorrent.support.nat;

import java.util.function.Function;

/** Where a test node sits in the emulated network: behind one home router, behind a carrier too, public, firewalled. */
public final class NetworkPositions {

    private NetworkPositions() {
    }

    /** How to build a node's network position. */
    public record Position(String label, Function<NatNetwork, NatNetwork.Node> build) {
        @Override
        public String toString() {
            return label;
        }
    }

    public static Position home(String label, NatBox.Type type, String externalIp, String hostIp) {
        return new Position(label, network -> network.node(label, hostIp,
                network.nat(type, externalIp).allocation(type == NatBox.Type.SYMMETRIC ? NatBox.Allocation.SEQUENTIAL
                        : NatBox.Allocation.PRESERVING)));
    }

    public static Position carrierGrade(String label, NatBox.Type carrier, String carrierIp, String homeIp,
            String hostIp) {
        return new Position(label, network -> network.node(label, hostIp,
                network.nat(NatBox.Type.PORT_RESTRICTED, homeIp).allocation(NatBox.Allocation.PRESERVING),
                network.nat(carrier, carrierIp).allocation(carrier == NatBox.Type.SYMMETRIC
                        ? NatBox.Allocation.SEQUENTIAL : NatBox.Allocation.PRESERVING)));
    }

    public static Position openHost(String label, String ip) {
        return new Position(label, network -> network.node(label, ip));
    }

    public static Position firewalled(String label, String ip) {
        return new Position(label, network -> network.node(label, ip, network.nat(NatBox.Type.IPV6_FIREWALL, ip)));
    }
}
