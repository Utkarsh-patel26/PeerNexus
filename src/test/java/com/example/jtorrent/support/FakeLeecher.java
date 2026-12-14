package com.example.jtorrent.support;

import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Loopback leecher that connects to a seeding session through the real {@link PeerConnection},
 * declares interest, waits for UNCHOKE and downloads blocks.
 */
public final class FakeLeecher implements AutoCloseable {

    private static final byte[] LEECHER_PEER_ID = "-FL0001-fakeleecher1".getBytes();

    private final PeerConnection connection;
    private final AtomicBoolean unchoked = new AtomicBoolean();
    private final AtomicLong bytesReceived = new AtomicLong();
    private final Thread reader;
    private final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);

    public FakeLeecher(byte[] infoHash, int port) throws IOException {
        this(infoHash, port, (String) null);
    }

    /**
     * Connect from a chosen loopback source address (for example 127.0.0.2), so a test can ban this leecher without
     * also banning the 127.0.0.1 seeder.
     */
    public FakeLeecher(byte[] infoHash, int port, com.example.jtorrent.encryption.EncryptionMode encryption)
            throws IOException {
        connection = new PeerConnection(infoHash, LEECHER_PEER_ID);
        connection.setEncryptionMode(encryption);
        connection.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
        connection.handshake();
        reader = new Thread(this::readLoop, "fake-leecher");
        reader.setDaemon(true);
        reader.start();
    }

    /** Connect as a PeerNexus node over the Noise channel, expecting the listener to be the given node (or any). */
    public FakeLeecher(byte[] infoHash, int port, com.example.jtorrent.identity.NodeIdentity me, byte[] expectedNodeId)
            throws IOException {
        connection = new PeerConnection(infoHash, LEECHER_PEER_ID);
        connection.useNoise(me, expectedNodeId);
        connection.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
        connection.handshake();
        reader = new Thread(this::readLoop, "fake-leecher");
        reader.setDaemon(true);
        reader.start();
    }

    public boolean isNoise() {
        return connection.isNoise();
    }

    public byte[] remoteNodeId() {
        return connection.remoteNodeId();
    }

    /** Connect to any address, for example the IPv6 loopback {@code ::1}. */
    public FakeLeecher(byte[] infoHash, InetSocketAddress target) throws IOException {
        connection = new PeerConnection(infoHash, LEECHER_PEER_ID);
        connection.connect(target, 5_000);
        connection.handshake();
        reader = new Thread(this::readLoop, "fake-leecher");
        reader.setDaemon(true);
        reader.start();
    }

    public boolean isEncrypted() {
        return connection.isEncrypted();
    }

    public FakeLeecher(byte[] infoHash, int port, String sourceAddress) throws IOException {
        connection = new PeerConnection(infoHash, LEECHER_PEER_ID);
        if (sourceAddress == null) {
            connection.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
        } else {
            java.net.Socket socket = new java.net.Socket();
            socket.bind(new InetSocketAddress(sourceAddress, 0));
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
            connection.accept(socket, 30_000);
        }
        connection.handshake();
        reader = new Thread(this::readLoop, "fake-leecher");
        reader.setDaemon(true);
        reader.start();
    }

    private void readLoop() {
        try {
            while (connection.isConnected()) {
                Message message = connection.receive();
                if (message == null) {
                    continue;
                }
                if (message.type() == Message.UNCHOKE) {
                    unchoked.set(true);
                } else if (message.type() == Message.CHOKE) {
                    unchoked.set(false);
                } else if (message.type() == Message.PIECE) {
                    bytesReceived.addAndGet(message.pieceBlock().length);
                }
            }
        } catch (Exception e) {
            // connection closed by the seeder or the test
        } finally {
            closed.countDown();
        }
    }

    /**
     * Send an extension handshake that names a node and says where this peer listens.
     *
     * @param nodeIdHex the NodeId to name (64 hex digits)
     * @param listenPort the port to say this peer listens on
     * @throws IOException if the connection is gone
     */
    public void sendNamingHandshake(String nodeIdHex, int listenPort) throws IOException {
        connection.send(com.example.jtorrent.peer.ExtendedMessage
                .createHandshake(java.util.Map.of(), 0, listenPort, nodeIdHex).toMessage());
    }

    /** Wait until the other side (or this test) has closed the connection. */
    public boolean awaitClosed(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException {
        return closed.await(timeout, unit);
    }

    public void sendInterested() throws IOException {
        connection.sendInterested();
    }

    public void request(int piece, int begin, int length) throws IOException {
        connection.send(Message.request(piece, begin, length));
    }

    public boolean isUnchoked() {
        return unchoked.get();
    }

    public long bytesReceived() {
        return bytesReceived.get();
    }

    @Override
    public void close() {
        connection.close();
    }
}
