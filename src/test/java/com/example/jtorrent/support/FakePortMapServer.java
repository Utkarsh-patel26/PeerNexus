package com.example.jtorrent.support;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A NAT-PMP (RFC 6886) or PCP (RFC 6887) server on a loopback UDP port. It records every mapping request and grants it
 * with the requested lifetime; a request with lifetime 0 is a deletion. The external address it reports is 203.0.113.9.
 */
public final class FakePortMapServer implements AutoCloseable {

    /** What a mapping request asked for. */
    public record Request(String protocol, int internalPort, int suggestedExternalPort, int lifetime) {
        public boolean isDelete() {
            return lifetime == 0;
        }
    }

    private final boolean pcp;
    private final DatagramSocket socket;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Thread thread;
    private volatile boolean answering = true;

    public FakePortMapServer(boolean pcp) throws IOException {
        this.pcp = pcp;
        this.socket = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        this.thread = new Thread(this::serve, pcp ? "fake-pcp" : "fake-nat-pmp");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    public int port() {
        return socket.getLocalPort();
    }

    /** Every mapping request received (external address requests are not listed). */
    public List<Request> requests() {
        return requests;
    }

    /** Receive requests but never answer, like a gateway that does not speak the protocol. */
    public void goSilent() {
        answering = false;
    }

    private void serve() {
        byte[] buffer = new byte[256];
        while (!socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                byte[] reply = pcp ? answerPcp(packet) : answerNatPmp(packet);
                if (reply != null && answering) {
                    socket.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
                }
            } catch (IOException e) {
                return;
            }
        }
    }

    private byte[] answerNatPmp(DatagramPacket packet) {
        ByteBuffer in = ByteBuffer.wrap(packet.getData(), 0, packet.getLength());
        in.get();
        int op = in.get() & 0xFF;
        if (op == 0) {
            return ByteBuffer.allocate(12).put((byte) 0).put((byte) 128).putShort((short) 0).putInt(1)
                    .put(new byte[] {(byte) 203, 0, 113, 9}).array();
        }
        in.getShort();
        int internal = in.getShort() & 0xFFFF;
        int external = in.getShort() & 0xFFFF;
        int lifetime = in.getInt();
        requests.add(new Request(op == 2 ? "TCP" : "UDP", internal, external, lifetime));
        return ByteBuffer.allocate(16).put((byte) 0).put((byte) (128 + op)).putShort((short) 0).putInt(1)
                .putShort((short) internal).putShort((short) (external == 0 ? internal : external)).putInt(lifetime)
                .array();
    }

    private byte[] answerPcp(DatagramPacket packet) {
        ByteBuffer in = ByteBuffer.wrap(packet.getData(), 0, packet.getLength());
        in.get();
        in.get();
        in.getShort();
        int lifetime = in.getInt();
        in.position(24);
        byte[] nonce = new byte[12];
        in.get(nonce);
        int protocol = in.get() & 0xFF;
        in.position(in.position() + 3);
        int internal = in.getShort() & 0xFFFF;
        int external = in.getShort() & 0xFFFF;
        requests.add(new Request(protocol == 6 ? "TCP" : "UDP", internal, external, lifetime));
        ByteBuffer out = ByteBuffer.allocate(60);
        out.put((byte) 2).put((byte) (128 + 1)).put((byte) 0).put((byte) 0).putInt(lifetime).putInt(1);
        out.position(24);
        out.put(nonce).put((byte) protocol).put(new byte[3]).putShort((short) internal)
                .putShort((short) (external == 0 ? internal : external));
        out.put(new byte[10]).put((byte) 0xFF).put((byte) 0xFF).put(new byte[] {(byte) 203, 0, 113, 9});
        return out.array();
    }

    @Override
    public void close() {
        socket.close();
    }
}
