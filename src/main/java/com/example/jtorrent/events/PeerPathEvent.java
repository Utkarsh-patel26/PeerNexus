package com.example.jtorrent.events;

import com.example.jtorrent.net.PathKind;
import java.net.InetSocketAddress;

/** Event fired when the way a peer is reached is known or changes (relay, punched, direct, LAN). */
public class PeerPathEvent extends TorrentEvent {

    private final byte[] infoHash;
    private final InetSocketAddress peerAddress;
    private final PathKind path;

    public PeerPathEvent(byte[] infoHash, InetSocketAddress peerAddress, PathKind path) {
        super();
        this.infoHash = infoHash;
        this.peerAddress = peerAddress;
        this.path = path;
    }

    @Override
    public byte[] getInfoHash() {
        return infoHash;
    }

    public InetSocketAddress getPeerAddress() {
        return peerAddress;
    }

    public PathKind getPath() {
        return path;
    }

    @Override
    public String toString() {
        return String.format("PeerPath[%s via %s]", peerAddress, path.label());
    }
}
