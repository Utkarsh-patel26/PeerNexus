package com.example.jtorrent.support;

import com.example.jtorrent.peer.ExtendedMessage;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.MetadataMessage;
import com.example.jtorrent.peer.PeerConnection;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Loopback seeder that completes the real BitTorrent handshake, announces every piece and serves
 * block requests from in-memory content.
 */
public final class FakeSeeder implements AutoCloseable {

    private static final int OWN_METADATA_ID = 3;
    private static final byte[] SEEDER_PEER_ID = "-FS0001-fakeseeder01".getBytes();

    private final byte[] infoHash;
    private final byte[] content;
    private final int pieceLength;
    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fake-seeder");
        t.setDaemon(true);
        return t;
    });
    private final List<byte[]> remotePeerIds = new CopyOnWriteArrayList<>();
    private final CountDownLatch firstHandshake = new CountDownLatch(1);
    private final AtomicLong bytesServed = new AtomicLong();
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final java.util.concurrent.CountDownLatch firstDisconnect = new java.util.concurrent.CountDownLatch(1);
    private volatile boolean serving = true;
    private boolean gated = false;
    private volatile boolean duplicateBlocks;
    private volatile boolean corrupt;
    private volatile int piecesOffered = Integer.MAX_VALUE;
    private volatile boolean offline;
    private final java.util.concurrent.atomic.AtomicInteger keepAlives = new java.util.concurrent.atomic.AtomicInteger();
    private volatile byte[] metadata;
    private volatile int clientMetadataId = 1;
    private final java.util.List<String> cancelled = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.List<String> requestedBlocks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<Integer> requestedPieces = new CopyOnWriteArrayList<>();
    private final List<Runnable> pendingReplies = new java.util.ArrayList<>();
    private volatile com.example.jtorrent.encryption.EncryptionMode encryption =
            com.example.jtorrent.encryption.EncryptionMode.DISABLED;
    private volatile com.example.jtorrent.identity.NodeIdentity noiseIdentity;
    private final java.util.concurrent.atomic.AtomicInteger noiseConnections =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger encryptedConnections =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger plaintextConnections =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger refusedConnections =
            new java.util.concurrent.atomic.AtomicInteger();

    public FakeSeeder(byte[] infoHash, byte[] content, int pieceLength) throws IOException {
        this(infoHash, content, pieceLength, "127.0.0.1");
    }

    /** Seeder listening on a chosen loopback address (for example 127.0.0.2). */
    public FakeSeeder(byte[] infoHash, byte[] content, int pieceLength, String bindAddress) throws IOException {
        this.infoHash = infoHash.clone();
        this.content = content.clone();
        this.pieceLength = pieceLength;
        this.server = new ServerSocket(0, 20, InetAddress.getByName(bindAddress));
        pool.submit(this::acceptLoop);
    }

    private final java.util.Queue<String> sources = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public java.util.List<String> clientSources() {
        return java.util.List.copyOf(sources);
    }

    public InetSocketAddress address() {
        return new InetSocketAddress(server.getInetAddress(), server.getLocalPort());
    }

    /** Peer IDs seen in handshakes received from clients. */
    public List<byte[]> remotePeerIds() {
        return remotePeerIds;
    }

    public boolean awaitHandshake(long timeout, TimeUnit unit) throws InterruptedException {
        return firstHandshake.await(timeout, unit);
    }

    /**
     * Understand Message Stream Encryption: ENABLED accepts encrypted and plaintext peers, FORCED only encrypted ones,
     * DISABLED (the default) treats an encrypted handshake as garbage and closes the connection.
     */
    public FakeSeeder encryption(com.example.jtorrent.encryption.EncryptionMode mode) {
        this.encryption = mode;
        return this;
    }

    /**
     * Answer PeerNexus nodes over the Noise channel as this node (a link's sender): a connection that opens with the
     * Noise magic gets a Noise handshake, anything else is treated as before.
     */
    public FakeSeeder noise(com.example.jtorrent.identity.NodeIdentity identity) {
        this.noiseIdentity = identity;
        return this;
    }

    public int noiseConnections() {
        return noiseConnections.get();
    }

    public int encryptedConnections() {
        return encryptedConnections.get();
    }

    public int plaintextConnections() {
        return plaintextConnections.get();
    }

    public int refusedConnections() {
        return refusedConnections.get();
    }

    /**
     * Serve the torrent's info dictionary over the BEP 9 metadata extension, so a magnet link can be resolved from this peer.
     *
     * @param infoDictionary the bencoded info dictionary
     * @return this seeder
     */
    public FakeSeeder withMetadata(byte[] infoDictionary) {
        this.metadata = infoDictionary.clone();
        return this;
    }

    /**
     * Behave as a PeerNexus node: name itself in the extension handshake so the client reconnects over Noise (needs
     * {@link #noise} for the identity and {@link #withMetadata} for the extension handshake to be answered).
     *
     * @return this seeder
     */
    public FakeSeeder namingItself() {
        this.namesItself = true;
        return this;
    }

    private volatile boolean namesItself;
    private volatile com.example.jtorrent.identity.NodeIdentity namedAs;

    /**
     * Name an identity in the extension handshake without being able to speak Noise (a liar, or a node that moved).
     *
     * @param identity the identity to name
     * @return this seeder
     */
    public FakeSeeder namingItselfAs(com.example.jtorrent.identity.NodeIdentity identity) {
        this.namedAs = identity;
        return this;
    }

    private final java.util.concurrent.atomic.AtomicInteger pexOffers = new java.util.concurrent.atomic.AtomicInteger();

    public int pexOffers() {
        return pexOffers.get();
    }

    private void answerExtended(PeerConnection connection, Message message) throws Exception {
        ExtendedMessage extended = ExtendedMessage.fromMessage(message);
        synchronized (connection) {
            if (extended.getExtensionId() == ExtendedMessage.HANDSHAKE_ID) {
                var handshake = extended.parseHandshake();
                if (handshake.get("m") instanceof Map<?, ?> extensions && extensions.containsKey("ut_pex")) {
                    pexOffers.incrementAndGet();
                }
                int id = ExtendedMessage.getUtMetadataId(handshake);
                if (id > 0) {
                    clientMetadataId = id;
                }
                com.example.jtorrent.identity.NodeIdentity naming = namedAs != null ? namedAs
                        : namesItself ? noiseIdentity : null;
                String named = naming != null ? java.util.HexFormat.of().formatHex(naming.nodeId()) : null;
                connection.send(ExtendedMessage.createHandshake(Map.of("ut_metadata", OWN_METADATA_ID), metadata.length,
                        0, named).toMessage());
            } else if (extended.getExtensionId() == OWN_METADATA_ID) {
                MetadataMessage request = MetadataMessage.fromExtendedMessage(extended);
                if (request.getMsgType() == MetadataMessage.REQUEST) {
                    int from = request.getPiece() * MetadataMessage.PIECE_SIZE;
                    byte[] slice = Arrays.copyOfRange(metadata, from, Math.min(from + MetadataMessage.PIECE_SIZE,
                            metadata.length));
                    connection.send(MetadataMessage.createData(request.getPiece(), metadata.length, slice)
                            .toExtendedMessage(clientMetadataId).toMessage());
                }
            }
        }
    }

    /** How many keep-alive messages the client has sent. */
    public int keepAlivesReceived() {
        return keepAlives.get();
    }

    /** The blocks ("piece:offset") the client has cancelled, in arrival order. */
    public java.util.List<String> cancelledBlocks() {
        return cancelled;
    }

    /** The blocks ("piece:offset") the client has requested, in arrival order. */
    public java.util.List<String> requestedBlocks() {
        return requestedBlocks;
    }

    /** Serve damaged data: the first byte of every block is flipped, so every piece fails verification. */
    public FakeSeeder corrupting() {
        corrupt = true;
        return this;
    }

    /** Have only the first {@code count} pieces: the bitfield says so and nothing else is served. */
    public FakeSeeder servingOnlyFirst(int count) {
        piecesOffered = count;
        return this;
    }

    /** Drop every connection and refuse new ones, like a sender whose machine has been switched off. */
    public FakeSeeder goOffline() {
        offline = true;
        for (Socket socket : sockets) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // dropping
            }
        }
        return this;
    }

    /**
     * Accept connections again, offering only the first {@code count} pieces from now on.
     *
     * @param count pieces offered to connections made from now on
     * @return this
     */
    public FakeSeeder comeBack(int count) {
        piecesOffered = count;
        offline = false;
        return this;
    }

    /** Answer every block request twice, like a peer whose reply crosses a retransmitted request. */
    public FakeSeeder duplicatingBlocks() {
        duplicateBlocks = true;
        return this;
    }

    /** Keep the connection open but never answer block requests (a peer that stalls). */
    public FakeSeeder stalling() {
        serving = false;
        return this;
    }

    /** Wait until a client connection has ended (closed by the client or by an error). */
    public boolean awaitDisconnect(long timeout, TimeUnit unit) throws InterruptedException {
        return firstDisconnect.await(timeout, unit);
    }

    /** Hold every block reply until {@link #release()} (requests are still recorded in arrival order). */
    public FakeSeeder gated() {
        synchronized (pendingReplies) {
            gated = true;
        }
        return this;
    }

    /** Send the replies held back by {@link #gated()}, in arrival order, and answer normally from now on. */
    public void release() {
        List<Runnable> toRun;
        synchronized (pendingReplies) {
            gated = false;
            toRun = new java.util.ArrayList<>(pendingReplies);
            pendingReplies.clear();
        }
        toRun.forEach(Runnable::run);
    }

    /** Piece indexes of the block requests received, in arrival order. */
    public List<Integer> requestedPieces() {
        return requestedPieces;
    }

    public long bytesServed() {
        return bytesServed.get();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                sources.add(socket.getInetAddress().getHostAddress());
                if (offline) {
                    socket.close();
                    continue;
                }
                sockets.add(socket);
                pool.submit(() -> serve(socket));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (PeerConnection connection = new PeerConnection(infoHash, SEEDER_PEER_ID)) {
            java.io.InputStream in = socket.getInputStream();
            java.io.OutputStream out = socket.getOutputStream();
            boolean encrypted = false;
            boolean noise = false;
            if (noiseIdentity != null) {
                byte[] magic = in.readNBytes(4);
                if (com.example.jtorrent.noise.NoiseChannel.startsLikeNoise(magic)) {
                    try {
                        var channel = com.example.jtorrent.noise.NoiseChannel.respond(in, out, magic, noiseIdentity,
                                com.example.jtorrent.noise.NoiseChannel.Options.defaults());
                        in = channel.in();
                        out = channel.out();
                        noise = true;
                        encrypted = true;
                    } catch (IOException e) {
                        refusedConnections.incrementAndGet();
                        return;
                    }
                } else {
                    in = new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(magic), in);
                }
            }
            if (noise) {
                noiseConnections.incrementAndGet();
            } else if (encryption != com.example.jtorrent.encryption.EncryptionMode.DISABLED) {
                byte[] first = in.readNBytes(20);
                boolean plain = first.length == 20 && first[0] == 19 && new String(first, 1, 19,
                        java.nio.charset.StandardCharsets.US_ASCII).equals("BitTorrent protocol");
                if (plain) {
                    if (encryption == com.example.jtorrent.encryption.EncryptionMode.FORCED) {
                        refusedConnections.incrementAndGet();
                        return;
                    }
                    in = new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(first), in);
                } else {
                    try {
                        var channel = com.example.jtorrent.encryption.MseHandshake.respond(in, out, first,
                                java.util.List.of(infoHash), encryption, null);
                        in = channel.in();
                        out = channel.out();
                        encrypted = channel.encrypted();
                    } catch (IOException e) {
                        refusedConnections.incrementAndGet();
                        return;
                    }
                }
            }
            connection.accept(socket, in, out, encrypted, 30_000);
            connection.handshake();
            (encrypted ? encryptedConnections : plaintextConnections).incrementAndGet();
            remotePeerIds.add(connection.remotePeerId().clone());
            firstHandshake.countDown();

            int pieces = (content.length + pieceLength - 1) / pieceLength;
            byte[] bitfield = new byte[(pieces + 7) / 8];
            for (int i = 0; i < Math.min(pieces, piecesOffered); i++) {
                bitfield[i / 8] |= (byte) (0x80 >> (i % 8));
            }
            connection.send(new Message(Message.BITFIELD, bitfield));
            connection.send(new Message(Message.UNCHOKE));

            while (!server.isClosed() && connection.isConnected()) {
                Message message = connection.receive();
                if (message != null && message.type() == Message.KEEP_ALIVE) {
                    keepAlives.incrementAndGet();
                }
                if (message != null && message.type() == Message.EXTENDED && metadata != null) {
                    answerExtended(connection, message);
                }
                if (message != null && message.type() == Message.CANCEL) {
                    ByteBuffer cancel = ByteBuffer.wrap(message.payload());
                    cancelled.add(cancel.getInt() + ":" + cancel.getInt());
                }
                if (message != null && message.type() == Message.REQUEST) {
                    ByteBuffer asked = ByteBuffer.wrap(message.payload());
                    requestedBlocks.add(asked.getInt() + ":" + asked.getInt());
                }
                if (message != null && serving && message.type() == Message.REQUEST) {
                    ByteBuffer request = ByteBuffer.wrap(message.payload());
                    int index = request.getInt();
                    int begin = request.getInt();
                    int length = request.getInt();
                    int from = index * pieceLength + begin;
                    byte[] block = Arrays.copyOfRange(content, from, Math.min(from + length, content.length));
                    if (corrupt && block.length > 0) {
                        block[0] ^= (byte) 0xFF;
                    }
                    requestedPieces.add(index);
                    Runnable reply = () -> {
                        try {
                            synchronized (connection) {
                                connection.send(Message.piece(index, begin, block));
                                if (duplicateBlocks) {
                                    connection.send(Message.piece(index, begin, block));
                                }
                            }
                            bytesServed.addAndGet(block.length);
                        } catch (Exception e) {
                            // connection closed meanwhile
                        }
                    };
                    synchronized (pendingReplies) {
                        if (gated) {
                            pendingReplies.add(reply);
                            continue;
                        }
                    }
                    reply.run();
                }
            }
        } catch (Exception e) {
            // connection ended; nothing to report in a test double
        } finally {
            firstDisconnect.countDown();
        }
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ignored) {
            // closing
        }
        for (Socket socket : sockets) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // closing
            }
        }
        pool.shutdownNow();
    }
}
