package com.example.jtorrent.noise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NoiseChannelTest {

    @TempDir
    Path tempDir;

    private NodeIdentity sender;
    private NodeIdentity recipient;
    private ServerSocket server;
    private final java.util.List<AutoCloseable> open = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        sender = new IdentityStore(tempDir.resolve("sender")).loadOrCreate();
        recipient = new IdentityStore(tempDir.resolve("recipient")).loadOrCreate();
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
    }

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        server.close();
    }

    /** A connected pair of sockets, optionally with a forwarder in between that may change bytes in transit. */
    private Socket[] pair(IntUnaryOperator tamperAt) throws Exception {
        if (tamperAt == null) {
            Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Socket accepted = server.accept();
            open.add(client);
            open.add(accepted);
            return new Socket[] {client, accepted};
        }
        ServerSocket middle = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        open.add(middle);
        Socket client = new Socket(InetAddress.getLoopbackAddress(), middle.getLocalPort());
        Socket fromClient = middle.accept();
        Socket toServer = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
        Socket accepted = server.accept();
        open.add(client);
        open.add(fromClient);
        open.add(toServer);
        open.add(accepted);
        Thread.ofPlatform().daemon().start(() -> pump(fromClient, toServer, tamperAt));
        Thread.ofPlatform().daemon().start(() -> pump(toServer, fromClient, i -> 0));
        return new Socket[] {client, accepted};
    }

    /** Copy bytes, XOR-ing each with the mask the operator gives for its position. */
    private static void pump(Socket from, Socket to, IntUnaryOperator maskAt) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buffer = new byte[8192];
            int position = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                for (int i = 0; i < n; i++) {
                    buffer[i] ^= (byte) maskAt.applyAsInt(position++);
                }
                out.write(buffer, 0, n);
                out.flush();
            }
            to.shutdownOutput();
        } catch (IOException e) {
            // the test closed the sockets
            return;
        }
    }

    private static NoiseChannel.Channel respondTo(Socket socket, NodeIdentity me, NoiseChannel.Options options)
            throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        byte[] first = new byte[20];
        in.readFully(first, 0, 4);
        return NoiseChannel.respond(in, socket.getOutputStream(), java.util.Arrays.copyOf(first, 4), me, options);
    }

    private NoiseChannel.Channel[] handshake(Socket[] sockets, byte[] expected, NoiseChannel.Options options)
            throws Exception {
        CompletableFuture<NoiseChannel.Channel> responder = CompletableFuture.supplyAsync(() -> {
            try {
                return respondTo(sockets[1], sender, options);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        NoiseChannel.Channel initiator = NoiseChannel.initiate(sockets[0].getInputStream(),
                sockets[0].getOutputStream(), recipient, expected, options);
        return new NoiseChannel.Channel[] {initiator, responder.get(10, TimeUnit.SECONDS)};
    }

    private static byte[] random(int length, long seed) {
        byte[] bytes = new byte[length];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        return new DataInputStream(in).readNBytes(length);
    }

    @Test
    void withTheNodeIdFromTheLinkTheIkHandshakeProvesBothSidesAndCarriesDataBothWays() throws Exception {
        NoiseChannel.Channel[] channels = handshake(pair(null), sender.nodeId(), NoiseChannel.Options.defaults());

        assertThat(channels[0].pattern()).isEqualTo(HandshakeState.Pattern.IK);
        assertThat(channels[0].remoteNodeId()).isEqualTo(sender.nodeId());
        assertThat(channels[1].remoteNodeId()).isEqualTo(recipient.nodeId());
        assertThat(channels[0].handshakeHash()).isEqualTo(channels[1].handshakeHash());
        byte[] down = random(700_000, 1);
        byte[] up = random(50_000, 2);
        CompletableFuture<Void> writing = CompletableFuture.runAsync(() -> {
            try {
                channels[1].out().write(down);
                channels[1].out().flush();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        channels[0].out().write(up);
        channels[0].out().flush();
        assertThat(readFully(channels[0].in(), down.length)).isEqualTo(down);
        assertThat(readFully(channels[1].in(), up.length)).isEqualTo(up);
        writing.get(10, TimeUnit.SECONDS);
    }

    @Test
    void withoutANodeIdTheXxHandshakeLearnsWhoTheOtherSideIs() throws Exception {
        NoiseChannel.Channel[] channels = handshake(pair(null), null, NoiseChannel.Options.defaults());

        assertThat(channels[0].pattern()).isEqualTo(HandshakeState.Pattern.XX);
        assertThat(channels[0].remoteNodeId()).isEqualTo(sender.nodeId());
        assertThat(channels[1].remoteNodeId()).isEqualTo(recipient.nodeId());
        channels[0].out().write("hello".getBytes());
        channels[0].out().flush();
        assertThat(readFully(channels[1].in(), 5)).isEqualTo("hello".getBytes());
    }

    @Test
    void aNodeThatIsNotTheOneInTheLinkCannotCompleteTheHandshake() throws Exception {
        NodeIdentity impostor = new IdentityStore(tempDir.resolve("impostor")).loadOrCreate();
        Socket[] sockets = pair(null);
        CompletableFuture<Throwable> atImpostor = CompletableFuture.supplyAsync(() -> {
            try {
                respondTo(sockets[1], impostor, NoiseChannel.Options.defaults());
                return null;
            } catch (IOException e) {
                return e;
            } finally {
                try {
                    sockets[1].close();
                } catch (IOException ignored) {
                    // closing
                }
            }
        });

        assertThatThrownBy(() -> NoiseChannel.initiate(sockets[0].getInputStream(), sockets[0].getOutputStream(),
                recipient, sender.nodeId(), NoiseChannel.Options.defaults())).isInstanceOf(IOException.class);
        assertThat(atImpostor.get(10, TimeUnit.SECONDS)).as("the impostor cannot even read the first message")
                .isInstanceOf(IOException.class);
    }

    @Test
    void anImpostorNamingTheSendersNodeIdWithItsOwnKeyIsRejected() throws Exception {
        NodeIdentity impostor = new IdentityStore(tempDir.resolve("impostor")).loadOrCreate();
        Socket[] sockets = pair(null);
        // the impostor answers an XX handshake with its own static key but the sender's NodeId as payload
        CompletableFuture<Void> lying = CompletableFuture.runAsync(() -> {
            try {
                DataInputStream in = new DataInputStream(sockets[1].getInputStream());
                in.readFully(new byte[5]);
                byte[] prologue = "peernexus-noise-v1X".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                HandshakeState hs = new HandshakeState(HandshakeState.Pattern.XX, false, prologue,
                        X25519.fromPrivate(impostor.noiseStaticPrivate()), null, null, new SecureRandom());
                byte[] first = new byte[in.readUnsignedShort()];
                in.readFully(first);
                hs.readMessage(first);
                byte[] second = hs.writeMessage(sender.nodeId());
                OutputStream out = sockets[1].getOutputStream();
                out.write(second.length >>> 8);
                out.write(second.length);
                out.write(second);
                out.flush();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertThatThrownBy(() -> NoiseChannel.initiate(sockets[0].getInputStream(), sockets[0].getOutputStream(),
                recipient, null, NoiseChannel.Options.defaults()))
                .isInstanceOf(IOException.class).hasMessageContaining("does not belong");
        lying.get(10, TimeUnit.SECONDS);
    }

    @Test
    void aRecordChangedInTransitIsRejected() throws Exception {
        AtomicLong flipAt = new AtomicLong(Long.MAX_VALUE);
        Socket[] sockets = pair(position -> position == flipAt.get() ? 0x01 : 0);
        NoiseChannel.Channel[] channels = handshake(sockets, sender.nodeId(), NoiseChannel.Options.defaults());
        // the IK handshake's first message is 5 + 2 + 96 + 32 bytes of payload and tags; flip a byte well after it
        flipAt.set(5 + 2 + 32 + 48 + 48 + 40);

        channels[0].out().write(random(1000, 3));
        channels[0].out().flush();

        assertThatThrownBy(() -> readFully(channels[1].in(), 1000)).isInstanceOf(IOException.class)
                .hasMessageContaining("altered");
    }

    @Test
    void theSendingKeyIsReplacedAfterTheByteLimitAndTheDataStillArrivesIntact() throws Exception {
        NoiseChannel.Options options = new NoiseChannel.Options(10_000, Long.MAX_VALUE, System::currentTimeMillis);
        NoiseChannel.Channel[] channels = handshake(pair(null), sender.nodeId(), options);
        byte[] data = random(200_000, 4);

        for (int i = 0; i < data.length; i += 5_000) {
            channels[0].out().write(data, i, 5_000);
            channels[0].out().flush();
        }

        assertThat(readFully(channels[1].in(), data.length)).isEqualTo(data);
        channels[0].out().write(7);
        channels[0].out().flush();
        assertThat(channels[1].in().read()).as("a byte sent after the last rekey record").isEqualTo(7);
        assertThat(channels[0].stats().sendRekeys()).isEqualTo(20);
        assertThat(channels[1].stats().receiveRekeys()).isEqualTo(20);
    }

    @Test
    void theSendingKeyIsReplacedAfterTheTimeLimit() throws Exception {
        AtomicLong clock = new AtomicLong(1_000);
        NoiseChannel.Options options = new NoiseChannel.Options(Long.MAX_VALUE, 60_000, clock::get);
        NoiseChannel.Channel[] channels = handshake(pair(null), sender.nodeId(), options);

        channels[0].out().write(new byte[100]);
        channels[0].out().flush();
        clock.addAndGet(60_000);
        channels[0].out().write(new byte[100]);
        channels[0].out().flush();
        channels[0].out().write(new byte[100]);
        channels[0].out().flush();

        assertThat(readFully(channels[1].in(), 300)).hasSize(300);
        assertThat(channels[0].stats().sendRekeys()).isEqualTo(1);
        assertThat(channels[1].stats().receiveRekeys()).isEqualTo(1);
    }

    @Test
    void anOversizedOrGarbageHandshakeIsRefusedWithoutReadingItAll() throws Exception {
        Socket[] sockets = pair(null);
        OutputStream out = sockets[0].getOutputStream();
        out.write(new byte[] {'P', 'N', 'X', 'N', 'I', (byte) 0xff, (byte) 0xff});
        out.flush();

        assertThatThrownBy(() -> respondTo(sockets[1], sender, NoiseChannel.Options.defaults()))
                .isInstanceOf(IOException.class).hasMessageContaining("longer than");

        Socket[] again = pair(null);
        again[0].getOutputStream().write(new byte[] {'P', 'N', 'X', 'N', 'Q'});
        again[0].getOutputStream().flush();
        assertThatThrownBy(() -> respondTo(again[1], sender, NoiseChannel.Options.defaults()))
                .isInstanceOf(IOException.class).hasMessageContaining("pattern");
    }
}
