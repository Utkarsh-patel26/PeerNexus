package com.example.jtorrent.dht;

import java.net.InetSocketAddress;

/**
 * A remote DHT node: its 20-byte id and UDP address.
 */
final class Contact {

    final byte[] id;
    final InetSocketAddress address;
    long lastSeen;

    Contact(byte[] id, InetSocketAddress address) {
        this.id = id.clone();
        this.address = address;
    }
}
