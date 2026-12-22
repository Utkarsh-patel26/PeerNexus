package com.example.jtorrent.discovery;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A local network for tests: real UDP sockets on 127.0.0.1, where a datagram sent by one member reaches every member
 * (itself included, as multicast loopback does). Used instead of the multicast group, which CI runners may not route.
 */
public final class LoopbackLsdNetwork {

    private final List<Member> members = new CopyOnWriteArrayList<>();
    private final String host;

    public LoopbackLsdNetwork() {
        this(LsdMessage.IPV4_HOST);
    }

    /** Simulate the requested multicast group's host header over local UDP. */
    public LoopbackLsdNetwork(String host) {
        this.host = host;
    }

    /**
     * Join the network.
     *
     * @return a transport on it
     * @throws SocketException if no socket can be opened
     */
    public Member join() throws SocketException {
        Member member = new Member(new DatagramSocket(0, InetAddress.getLoopbackAddress()));
        members.add(member);
        return member;
    }

    /** One computer on the network. */
    public final class Member implements LsdTransport {
        private final DatagramSocket socket;
        final AtomicInteger sent = new AtomicInteger();

        private Member(DatagramSocket socket) {
            this.socket = socket;
        }

        @Override
        public String host() {
            return host;
        }

        @Override
        public void send(byte[] message) throws IOException {
            sent.incrementAndGet();
            for (Member member : members) {
                if (!member.socket.isClosed()) {
                    socket.send(new DatagramPacket(message, message.length,
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), member.socket.getLocalPort())));
                }
            }
        }

        /**
         * Send raw bytes as if from this member, for hostile-input tests.
         *
         * @param bytes the datagram
         * @throws IOException if it cannot be sent
         */
        public void sendRaw(byte[] bytes) throws IOException {
            for (Member member : members) {
                if (member != this && !member.socket.isClosed()) {
                    socket.send(new DatagramPacket(bytes, bytes.length,
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), member.socket.getLocalPort())));
                }
            }
        }

        public int sentCount() {
            return sent.get();
        }

        @Override
        public Received receive() throws IOException {
            byte[] buffer = new byte[LsdMessage.MAX_SIZE];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (SocketException e) {
                if (socket.isClosed()) {
                    return null;
                }
                throw e;
            }
            return new Received(buffer, packet.getLength(), packet.getAddress());
        }

        @Override
        public void close() {
            socket.close();
        }
    }
}
