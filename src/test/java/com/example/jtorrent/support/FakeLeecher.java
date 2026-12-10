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

    public FakeLeecher(byte[] infoHash, int port) throws IOException {
        connection = new PeerConnection(infoHash, LEECHER_PEER_ID);
        connection.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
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
        }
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
