package com.example.jtorrent.dht;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * BEP 5 / BEP 32 compact node info: {@code nodes} (26 bytes per IPv4 node) and
 * {@code nodes6} (38 bytes per IPv6 node).
 */
final class CompactNodes {

    static final int IPV4_ENTRY = 26;
    static final int IPV6_ENTRY = 38;

    private CompactNodes() {
    }

    static byte[] encode4(Collection<Contact> contacts) {
        return encode(contacts, 4);
    }

    static byte[] encode6(Collection<Contact> contacts) {
        return encode(contacts, 16);
    }

    private static byte[] encode(Collection<Contact> contacts, int addressLength) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Contact contact : contacts) {
            InetAddress address = contact.address.getAddress();
            byte[] ip = address == null ? null : address.getAddress();
            if (ip == null || ip.length != addressLength) {
                continue;
            }
            out.writeBytes(contact.id);
            out.writeBytes(ip);
            out.write(contact.address.getPort() >> 8);
            out.write(contact.address.getPort());
        }
        return out.toByteArray();
    }

    static List<Contact> decode4(byte[] compact) {
        return decode(compact, 4);
    }

    static List<Contact> decode6(byte[] compact) {
        return decode(compact, 16);
    }

    private static List<Contact> decode(byte[] compact, int addressLength) {
        List<Contact> contacts = new ArrayList<>();
        if (compact == null) {
            return contacts;
        }
        int entry = 20 + addressLength + 2;
        for (int offset = 0; offset + entry <= compact.length; offset += entry) {
            try {
                byte[] id = Arrays.copyOfRange(compact, offset, offset + 20);
                byte[] ip = Arrays.copyOfRange(compact, offset + 20, offset + 20 + addressLength);
                int portOffset = offset + 20 + addressLength;
                int port = ((compact[portOffset] & 0xFF) << 8) | (compact[portOffset + 1] & 0xFF);
                contacts.add(new Contact(id, new InetSocketAddress(InetAddress.getByAddress(ip), port)));
            } catch (Exception e) {
                // skip an entry that is not a valid address
            }
        }
        return contacts;
    }
}
