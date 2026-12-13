package com.example.jtorrent.support;

import com.example.jtorrent.holepunch.HolepunchMessage;
import com.example.jtorrent.peer.ExtendedMessage;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.peer.UtPex;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A peer that speaks ut_pex and (if asked to) ut_holepunch: it advertises them with its listening port, unchokes the
 * client, records every holepunch message the client sends, and can send holepunch and pex messages itself.
 */
public final class FakeHolepunchPeer implements AutoCloseable {

    /** The extension id this peer wants ut_holepunch messages under. */
    public static final int OWN_HOLEPUNCH_ID = 9;
    /** The extension id this peer wants ut_pex messages under. */
    public static final int OWN_PEX_ID = 7;

    private static final byte[] PEER_ID = "-FAKEHPP-00000000001".getBytes();

    private final byte[] infoHash;
    private final boolean advertiseHolepunch;
    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "fake-holepunch-peer");
        thread.setDaemon(true);
        return thread;
    });
    private final List<Map<String, Object>> clientHandshakes = new CopyOnWriteArrayList<>();
    private final List<HolepunchMessage> received = new CopyOnWriteArrayList<>();
    private final List<PeerConnection> connections = new CopyOnWriteArrayList<>();
    private final AtomicInteger accepted = new AtomicInteger();

    public FakeHolepunchPeer(byte[] infoHash, boolean advertiseHolepunch) throws IOException {
        this.infoHash = infoHash.clone();
        this.advertiseHolepunch = advertiseHolepunch;
        this.server = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        pool.submit(this::acceptLoop);
    }

    public InetSocketAddress address() {
        return new InetSocketAddress(server.getInetAddress(), server.getLocalPort());
    }

    public int accepted() {
        return accepted.get();
    }

    /** The holepunch messages the client sent. */
    public List<HolepunchMessage> received() {
        return received;
    }

    public boolean clientIsConnected() {
        return !clientHandshakes.isEmpty() && connections.stream().anyMatch(PeerConnection::isConnected);
    }

    /** Send a holepunch message to the client under the id it asked for. */
    public void send(HolepunchMessage message) throws Exception {
        for (PeerConnection connection : connections) {
            if (connection.isConnected() && !clientHandshakes.isEmpty()) {
                int id = clientId(HolepunchMessage.NAME);
                synchronized (connection) {
                    connection.send(new ExtendedMessage(id, message.encode()).toMessage());
                }
            }
        }
    }

    /** Send a ut_pex message to the client. */
    public void sendPex(List<InetSocketAddress> added) throws Exception {
        for (PeerConnection connection : connections) {
            if (connection.isConnected() && !clientHandshakes.isEmpty()) {
                byte[] payload = UtPex.encode(added, java.util.Collections.nCopies(added.size(), 0), List.of());
                synchronized (connection) {
                    connection.send(new ExtendedMessage(clientId(UtPex.NAME), payload).toMessage());
                }
            }
        }
    }

    private int clientId(String name) {
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) clientHandshakes.get(0).get("m");
        Object id = m == null ? null : m.get(name);
        if (id instanceof Long value) {
            return value.intValue();
        }
        throw new IllegalStateException("The client did not advertise " + name);
    }

    /** Whether the client's extended handshake named this extension. */
    public boolean clientAdvertises(String name) {
        if (clientHandshakes.isEmpty()) {
            return false;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) clientHandshakes.get(0).get("m");
        return m != null && m.get(name) instanceof Long;
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                accepted.incrementAndGet();
                pool.submit(() -> serve(socket));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (PeerConnection connection = new PeerConnection(infoHash, PEER_ID)) {
            connection.accept(socket, 30_000);
            connection.handshake();
            connections.add(connection);
            Map<String, Integer> extensions = advertiseHolepunch
                    ? Map.of(UtPex.NAME, OWN_PEX_ID, HolepunchMessage.NAME, OWN_HOLEPUNCH_ID)
                    : Map.of(UtPex.NAME, OWN_PEX_ID);
            connection.send(ExtendedMessage.createHandshake(extensions, 0, server.getLocalPort()).toMessage());
            connection.send(new Message(Message.UNCHOKE));
            while (!server.isClosed() && connection.isConnected()) {
                Message message = connection.receive();
                if (message == null || message.type() != Message.EXTENDED) {
                    continue;
                }
                ExtendedMessage extended = ExtendedMessage.fromMessage(message);
                if (extended.getExtensionId() == ExtendedMessage.HANDSHAKE_ID) {
                    clientHandshakes.add(extended.parseHandshake());
                } else if (extended.getExtensionId() == OWN_HOLEPUNCH_ID) {
                    HolepunchMessage.decode(extended.getPayload()).ifPresent(received::add);
                }
            }
        } catch (Exception e) {
            // connection ended
        }
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ignored) {
            // closing
        }
        connections.forEach(PeerConnection::close);
        pool.shutdownNow();
    }
}
