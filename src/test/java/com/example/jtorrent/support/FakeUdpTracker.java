package com.example.jtorrent.support;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process UDP tracker (BEP 15) on loopback that records every announce it receives.
 */
public final class FakeUdpTracker implements AutoCloseable {

    /** One recorded announce. */
    public record Announce(String event, long uploaded, long downloaded, long left, byte[] peerId,
            byte[] infoHash, int port) {
    }

    private static final long CONNECTION_ID = 0x1122334455667788L;

    private final DatagramSocket socket;
    private final Thread thread;
    private final List<Announce> announces = new CopyOnWriteArrayList<>();
    private volatile List<InetSocketAddress> peers = List.of();
    private volatile int intervalSeconds = 1800;

    public FakeUdpTracker() throws IOException {
        socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        thread = new Thread(this::serve, "fake-udp-tracker");
        thread.setDaemon(true);
        thread.start();
    }

    private void serve() {
        byte[] buffer = new byte[2048];
        while (!socket.isClosed()) {
            DatagramPacket in = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(in);
            } catch (IOException e) {
                return;
            }
            ByteBuffer request = ByteBuffer.wrap(Arrays.copyOf(in.getData(), in.getLength()));
            long first = request.getLong();
            int action = request.getInt();
            int transactionId = request.getInt();
            byte[] reply;
            if (action == 0) {
                ByteBuffer out = ByteBuffer.allocate(16);
                out.putInt(0).putInt(transactionId).putLong(CONNECTION_ID);
                reply = out.array();
            } else if (action == 1 && first == CONNECTION_ID) {
                byte[] infoHash = new byte[20];
                byte[] peerId = new byte[20];
                request.get(infoHash);
                request.get(peerId);
                long downloaded = request.getLong();
                long left = request.getLong();
                long uploaded = request.getLong();
                int event = request.getInt();
                request.getInt();
                request.getInt();
                request.getInt();
                int port = request.getShort() & 0xFFFF;
                announces.add(new Announce(eventName(event), uploaded, downloaded, left, peerId,
                        infoHash, port));
                ByteBuffer out = ByteBuffer.allocate(20 + peers.size() * 6);
                out.putInt(1).putInt(transactionId).putInt(intervalSeconds).putInt(0).putInt(0);
                for (InetSocketAddress peer : peers) {
                    out.put(peer.getAddress().getAddress()).putShort((short) peer.getPort());
                }
                reply = out.array();
            } else {
                continue;
            }
            try {
                socket.send(new DatagramPacket(reply, reply.length, in.getSocketAddress()));
            } catch (IOException e) {
                return;
            }
        }
    }

    private static String eventName(int event) {
        return switch (event) {
            case 1 -> "completed";
            case 2 -> "started";
            case 3 -> "stopped";
            default -> "";
        };
    }

    public String announceUrl() {
        return "udp://127.0.0.1:" + socket.getLocalPort() + "/announce";
    }

    public List<Announce> announces() {
        return announces;
    }

    public List<String> events() {
        return announces.stream().map(Announce::event).toList();
    }

    public FakeUdpTracker returningPeers(InetSocketAddress... peers) {
        this.peers = List.of(peers);
        return this;
    }

    public FakeUdpTracker withInterval(int seconds) {
        this.intervalSeconds = seconds;
        return this;
    }

    @Override
    public void close() {
        socket.close();
        try {
            thread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
