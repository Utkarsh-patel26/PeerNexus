package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.noise.NoiseChannel;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A relay in the middle: everything the recipient sends to the relay is captured. With Noise over the relay session
 * not one sample of the piece data appears in the capture; without it (the control) it does.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RelayNoiseTest {

    @TempDir
    Path tempDir;

    private RelayServer server;
    private ServerSocket tap;
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final java.util.List<AutoCloseable> open = new java.util.ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        if (tap != null) {
            tap.close();
        }
        if (server != null) {
            server.close();
        }
    }

    /** A wiretap in front of the relay: forwards both ways and records what the recipient sends. */
    private InetSocketAddress tapInFrontOfRelay() throws IOException {
        tap = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread.ofPlatform().daemon().start(() -> {
            try {
                Socket client = tap.accept();
                Socket relay = new Socket(InetAddress.getLoopbackAddress(), server.tcpPort());
                open.add(client);
                open.add(relay);
                Thread.ofPlatform().daemon().start(() -> copy(relay, client, null));
                copy(client, relay, captured);
            } catch (IOException e) {
                // the test is over
                return;
            }
        });
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), tap.getLocalPort());
    }

    private static void copy(Socket from, Socket to, ByteArrayOutputStream record) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                if (record != null) {
                    synchronized (record) {
                        record.write(buffer, 0, n);
                    }
                }
                out.write(buffer, 0, n);
                out.flush();
            }
        } catch (IOException e) {
            // closed
            return;
        }
    }

    private RelaySession[] sessionThroughTap(NodeIdentity recipient, NodeIdentity sender) throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        RelayTestSupport.Acceptor atSender = new RelayTestSupport.Acceptor();
        RelayClient senderClient = RelayClient.connect(RelayTestSupport.address(server), sender, atSender);
        RelayClient recipientClient = RelayClient.connect(tapInFrontOfRelay(), recipient,
                new RelayTestSupport.Acceptor());
        open.add(senderClient);
        open.add(recipientClient);
        RelaySession toSender = recipientClient.open(sender.nodeId(), new byte[32], Duration.ofSeconds(10));
        RelaySession toRecipient = atSender.sessions.poll(10, TimeUnit.SECONDS);
        assertThat(toRecipient).isNotNull();
        return new RelaySession[] {toSender, toRecipient};
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private byte[] capturedBytes() {
        synchronized (captured) {
            return captured.toByteArray();
        }
    }

    private static byte[] piece() {
        byte[] piece = new byte[64 * 1024];
        new Random(77).nextBytes(piece);
        return piece;
    }

    @Test
    void withNoiseTheRelaySeesNoPieceBytesAtAll() throws Exception {
        NodeIdentity recipient = RelayTestSupport.identity(tempDir, "recipient");
        NodeIdentity sender = RelayTestSupport.identity(tempDir, "sender");
        RelaySession[] sessions = sessionThroughTap(recipient, sender);
        CompletableFuture<NoiseChannel.Channel> atSender = CompletableFuture.supplyAsync(() -> {
            try {
                InputStream in = sessions[1].inputStream(Duration.ofSeconds(10));
                byte[] first = new DataInputStream(in).readNBytes(4);
                return NoiseChannel.respond(in, sessions[1].outputStream(), first, sender,
                        NoiseChannel.Options.defaults());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        NoiseChannel.Channel channel = NoiseChannel.initiate(sessions[0].inputStream(Duration.ofSeconds(10)),
                sessions[0].outputStream(), recipient, sender.nodeId(), NoiseChannel.Options.defaults());
        NoiseChannel.Channel senderSide = atSender.get(10, TimeUnit.SECONDS);
        byte[] piece = piece();

        channel.out().write(piece);
        channel.out().flush();
        byte[] received = new DataInputStream(senderSide.in()).readNBytes(piece.length);

        assertThat(received).isEqualTo(piece);
        byte[] wire = capturedBytes();
        assertThat(wire.length).as("the tap saw the transfer").isGreaterThan(piece.length);
        for (int at = 0; at + 32 <= piece.length; at += 1024) {
            assertThat(contains(wire, java.util.Arrays.copyOfRange(piece, at, at + 32)))
                    .as("piece bytes at " + at + " on the relay's wire").isFalse();
        }
    }

    @Test
    void withoutNoiseTheSameTapDoesSeeThePieceBytes() throws Exception {
        NodeIdentity recipient = RelayTestSupport.identity(tempDir, "recipient");
        NodeIdentity sender = RelayTestSupport.identity(tempDir, "sender");
        RelaySession[] sessions = sessionThroughTap(recipient, sender);
        byte[] piece = piece();

        OutputStream out = sessions[0].outputStream();
        out.write(piece);
        out.flush();
        byte[] received = new DataInputStream(sessions[1].inputStream(Duration.ofSeconds(10))).readNBytes(piece.length);

        assertThat(received).isEqualTo(piece);
        assertThat(contains(capturedBytes(), java.util.Arrays.copyOfRange(piece, 4096, 4128))).isTrue();
    }
}
