package com.example.jtorrent.support;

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
 * A peer that speaks the extension protocol: it accepts connections, unchokes the client at once, advertises ut_pex
 * under its own extension id, records the client's extended handshake and every ut_pex message the client sends, and can
 * send ut_pex messages itself.
 */
public final class FakePexPeer implements AutoCloseable {

    /** The extension id this peer wants ut_pex messages under. */
    public static final int OWN_PEX_ID = 7;

    private static final byte[] PEER_ID = "-FAKEPEX-00000000001".getBytes();

    private final byte[] infoHash;
    private final boolean advertisePex;
    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "fake-pex-peer");
        thread.setDaemon(true);
        return thread;
    });
    private final List<Map<String, Object>> clientHandshakes = new CopyOnWriteArrayList<>();
    private final List<UtPex.Message> received = new CopyOnWriteArrayList<>();
    private final List<PeerConnection> connections = new CopyOnWriteArrayList<>();
    private final AtomicInteger accepted = new AtomicInteger();

    public FakePexPeer(byte[] infoHash, boolean advertisePex) throws IOException {
        this(infoHash, advertisePex, "127.0.0.1");
    }

    public FakePexPeer(byte[] infoHash, boolean advertisePex, String bindAddress) throws IOException {
        this.infoHash = infoHash.clone();
        this.advertisePex = advertisePex;
        this.server = new ServerSocket(0, 20, InetAddress.getByName(bindAddress));
        pool.submit(this::acceptLoop);
    }

    public InetSocketAddress address() {
        return new InetSocketAddress(server.getInetAddress(), server.getLocalPort());
    }

    /** Connections accepted so far (handshake not necessarily complete). */
    public int accepted() {
        return accepted.get();
    }

    /** The extended handshake dictionaries the client sent. */
    public List<Map<String, Object>> clientHandshakes() {
        return clientHandshakes;
    }

    /** The ut_pex messages the client sent. */
    public List<UtPex.Message> receivedPex() {
        return received;
    }

    /** Send a ut_pex message to every connected client, using the id the client asked for. */
    public void sendPex(List<InetSocketAddress> added, List<InetSocketAddress> dropped) throws Exception {
        for (PeerConnection connection : connections) {
            if (!connection.isConnected() || clientHandshakes.isEmpty()) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) clientHandshakes.get(0).get("m");
            Object id = m == null ? null : m.get(UtPex.NAME);
            if (id instanceof Long clientId) {
                byte[] payload = UtPex.encode(added, java.util.Collections.nCopies(added.size(), 0), dropped);
                synchronized (connection) {
                    connection.send(new ExtendedMessage(clientId.intValue(), payload).toMessage());
                }
            }
        }
    }

    /** Close every connection from clients (the listening socket stays open). */
    public void disconnectClients() {
        connections.forEach(PeerConnection::close);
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
            Map<String, Integer> extensions = advertisePex ? Map.of(UtPex.NAME, OWN_PEX_ID) : Map.of();
            connection.send(ExtendedMessage.createHandshake(extensions, 0).toMessage());
            connection.send(new Message(Message.UNCHOKE));
            while (!server.isClosed() && connection.isConnected()) {
                Message message = connection.receive();
                if (message == null || message.type() != Message.EXTENDED) {
                    continue;
                }
                ExtendedMessage extended = ExtendedMessage.fromMessage(message);
                if (extended.getExtensionId() == ExtendedMessage.HANDSHAKE_ID) {
                    clientHandshakes.add(extended.parseHandshake());
                } else if (extended.getExtensionId() == OWN_PEX_ID) {
                    received.add(UtPex.decode(extended.getPayload()));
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
