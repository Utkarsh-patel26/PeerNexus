package com.example.jtorrent.encryption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The handshake against transcripts built by an independent implementation of the specification (zero-length pads,
 * private keys 01..14 and 65..78, torrent hash A0..B3), and between two of our own endpoints over real sockets.
 */
@Timeout(60)
class MseHandshakeTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final byte[] SKEY = range(0xA0, 20);

    private static final String INITIATOR_WIRE = "96e112dab29e8c5272accb9b17b26887ce54a144a4e3b697c7d159b7a817e556b0918db2b4c658e02a87f7e5fb14b18a553e084cbf3dad2d30f16596ccb982d406258c61b30c5c1dae2ddc60bdbd48d79896312aad63238c39e1a633821eb69378fffb0f23055a793ff7609f359e04e383ec3505fcfad34890e94b632f779bca5563d5b46411aacfc74e6fbf252338a9c484c3de4f8f2d3b";
    private static final String RESPONDER_WIRE = "d32ae8cedd0de9ca4fe67e35626bb8c7cdb0966727d899f6a62fdb2b68817f9ddc4b684e3eb34030b8dba4e028b7cff3264020340cb4eab61923cdc4e4216ba873368d83f0a38e497f1f6b4e3d2012eb91a3ee6056f966f9eae732089b6fa46eeba8d61108ceeec0cca828d3e71a";
    private static final String INITIATOR_THEN_PING = "b27d1c1e";
    private static final String RESPONDER_THEN_PONG = "77ddbf94";
    private static final String INITIATOR_WITH_IA = "96e112dab29e8c5272accb9b17b26887ce54a144a4e3b697c7d159b7a817e556b0918db2b4c658e02a87f7e5fb14b18a553e084cbf3dad2d30f16596ccb982d406258c61b30c5c1dae2ddc60bdbd48d79896312aad63238c39e1a633821eb69378fffb0f23055a793ff7609f359e04e383ec3505fcfad34890e94b632f779bca5563d5b46411aacfc74e6fbf252338a9c484c3de4f8f2d3c8b555f1dbf613d";
    private static final String INITIATOR_THEN_HELLO = "a9e433e12c";
    private static final String RESPONDER_THEN_WORLD = "70dda39fbb";

    private static byte[] range(int from, int count) {
        byte[] bytes = new byte[count];
        for (int i = 0; i < count; i++) {
            bytes[i] = (byte) (from + i);
        }
        return bytes;
    }

    /** Random numbers a test chooses: the 20-byte private key, and every pad of length zero. */
    private static final class ScriptedRandom extends Random {
        private static final long serialVersionUID = 1L;
        private final byte[] privateKey;

        ScriptedRandom(byte[] privateKey) {
            this.privateKey = privateKey;
        }

        @Override
        public void nextBytes(byte[] bytes) {
            if (bytes.length == 20) {
                System.arraycopy(privateKey, 0, bytes, 0, 20);
            }
        }

        @Override
        public int nextInt(int bound) {
            return 0;
        }
    }

    @Test
    void theInitiatorWritesExactlyWhatTheSpecificationSaysAndThenEncryptsWithTheSameStream() throws Exception {
        byte[] reply = HEX.parseHex(RESPONDER_WIRE + RESPONDER_THEN_PONG);
        ByteArrayOutputStream wire = new ByteArrayOutputStream();

        MseHandshake.Channel channel = MseHandshake.initiate(new ByteArrayInputStream(reply), wire, SKEY,
                EncryptionMode.ENABLED, new ScriptedRandom(range(1, 20)));

        assertThat(HEX.formatHex(wire.toByteArray())).isEqualTo(INITIATOR_WIRE);
        assertThat(channel.encrypted()).isTrue();
        channel.out().write("ping".getBytes(StandardCharsets.US_ASCII));
        byte[] all = wire.toByteArray();
        assertThat(HEX.formatHex(all, all.length - 4, all.length)).isEqualTo(INITIATOR_THEN_PING);
        assertThat(new String(channel.in().readNBytes(4), StandardCharsets.US_ASCII)).isEqualTo("pong");
    }

    @Test
    void theResponderAnswersAnIndependentlyBuiltTranscriptAndReadsTheInitialPayload() throws Exception {
        byte[] request = HEX.parseHex(INITIATOR_WITH_IA + INITIATOR_THEN_HELLO);
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        byte[] found = new byte[20];

        MseHandshake.Channel channel = MseHandshake.respond(new ByteArrayInputStream(request), wire, new byte[0],
                List.of(range(1, 20), SKEY), EncryptionMode.ENABLED, found, new ScriptedRandom(range(101, 20)));

        assertThat(HEX.formatHex(wire.toByteArray())).isEqualTo(RESPONDER_WIRE);
        assertThat(found).as("the torrent the peer asked for").isEqualTo(SKEY);
        assertThat(channel.encrypted()).isTrue();
        assertThat(new String(channel.in().readNBytes(7), StandardCharsets.US_ASCII)).isEqualTo("IA-data");
        assertThat(new String(channel.in().readNBytes(5), StandardCharsets.US_ASCII)).isEqualTo("hello");
        channel.out().write("world".getBytes(StandardCharsets.US_ASCII));
        byte[] all = wire.toByteArray();
        assertThat(HEX.formatHex(all, all.length - 5, all.length)).isEqualTo(RESPONDER_THEN_WORLD);
    }

    @Test
    void aResponderThatAlreadyReadTheStartOfTheStreamStillWorks() throws Exception {
        byte[] request = HEX.parseHex(INITIATOR_WITH_IA);
        byte[] taken = java.util.Arrays.copyOfRange(request, 0, 20);
        byte[] rest = java.util.Arrays.copyOfRange(request, 20, request.length);

        MseHandshake.Channel channel = MseHandshake.respond(new ByteArrayInputStream(rest),
                new ByteArrayOutputStream(), taken, List.of(SKEY), EncryptionMode.ENABLED, null,
                new ScriptedRandom(range(101, 20)));

        assertThat(new String(channel.in().readNBytes(7), StandardCharsets.US_ASCII)).isEqualTo("IA-data");
    }

    @Test
    void aWrongInfoHashInReq2IsRejected() {
        byte[] request = HEX.parseHex(INITIATOR_WITH_IA);

        assertThatThrownBy(() -> MseHandshake.respond(new ByteArrayInputStream(request), new ByteArrayOutputStream(),
                new byte[0], List.of(range(0x10, 20), range(0x30, 20)), EncryptionMode.ENABLED, null,
                new ScriptedRandom(range(101, 20))))
                .isInstanceOf(MseHandshake.MseException.class)
                .hasMessage("The peer asked for a torrent we do not serve");
    }

    @Test
    void anInvalidDiffieHellmanValueIsRejectedBeforeAnythingIsAnswered() {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();

        assertThatThrownBy(() -> MseHandshake.respond(new ByteArrayInputStream(new byte[300]), wire, new byte[0],
                List.of(SKEY), EncryptionMode.ENABLED, null))
                .isInstanceOf(MseHandshake.MseException.class)
                .hasMessage("The peer's public key is not a valid Diffie-Hellman value");
        assertThat(wire.size()).isZero();
    }

    @Test
    void randomBytesInPlaceOfTheHandshakeFail() {
        byte[] noise = new byte[2000];
        new Random(5).nextBytes(noise);

        assertThatThrownBy(() -> MseHandshake.respond(new ByteArrayInputStream(noise), new ByteArrayOutputStream(),
                new byte[0], List.of(SKEY), EncryptionMode.ENABLED, null)).isInstanceOf(IOException.class);
    }

    @Test
    void anInitiatorWhoseSynchronisationMarkerNeverComesGivesUp() {
        // a valid-looking public key followed by endless filler instead of the encrypted verification constant
        MessageStreamEncryption peer = new MessageStreamEncryption();
        peer.generateKeyPair(range(101, 20));
        byte[] answer = new byte[96 + 2000];
        System.arraycopy(peer.getPublicKey(), 0, answer, 0, 96);

        assertThatThrownBy(() -> MseHandshake.initiate(new ByteArrayInputStream(answer), new ByteArrayOutputStream(),
                SKEY, EncryptionMode.ENABLED)).isInstanceOf(MseHandshake.MseException.class)
                .hasMessage("The synchronisation marker was not found");
    }

    /** A peer that offers plaintext only is answered with plaintext by a node that allows it, and the initiator takes it. */
    @Test
    void whenOnlyPlaintextIsOfferedTheResponderSelectsItAndBothSidesCarryOnUnencrypted() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<MseHandshake.Channel> accepted = new CompletableFuture<>();
            CompletableFuture<byte[]> serverSaw = new CompletableFuture<>();
            CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    MseHandshake.Channel channel = MseHandshake.respond(socket.getInputStream(),
                            socket.getOutputStream(), new byte[0], List.of(SKEY), EncryptionMode.ENABLED, null);
                    accepted.complete(channel);
                    serverSaw.complete(channel.in().readNBytes(5));
                } catch (IOException e) {
                    accepted.completeExceptionally(e);
                    serverSaw.completeExceptionally(e);
                }
            });
            try (Socket socket = new Socket("127.0.0.1", server.getLocalPort())) {
                MseHandshake.Channel channel = MseHandshake.initiate(socket.getInputStream(), socket.getOutputStream(), SKEY,
                        MessageStreamEncryption.CryptoMode.PLAINTEXT.getValue(), new Random(7));
                assertThat(channel.encrypted()).as("initiator").isFalse();
                channel.out().write("plain".getBytes(StandardCharsets.US_ASCII));
                channel.out().flush();
                assertThat(new String(serverSaw.get(20, java.util.concurrent.TimeUnit.SECONDS), StandardCharsets.US_ASCII))
                        .isEqualTo("plain");
                assertThat(accepted.get().encrypted()).as("responder").isFalse();
            }
        }
    }

    @Test
    void aNodeThatRequiresEncryptionRefusesAPeerThatOffersPlaintextOnly() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Throwable> refused = new CompletableFuture<>();
            CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    MseHandshake.respond(socket.getInputStream(), socket.getOutputStream(), new byte[0], List.of(SKEY),
                            EncryptionMode.FORCED, null);
                    refused.complete(null);
                } catch (IOException e) {
                    refused.complete(e);
                }
            });
            try (Socket socket = new Socket("127.0.0.1", server.getLocalPort())) {
                socket.setSoTimeout(5000);
                try {
                    MseHandshake.initiate(socket.getInputStream(), socket.getOutputStream(), SKEY,
                            MessageStreamEncryption.CryptoMode.PLAINTEXT.getValue(), new Random(8));
                } catch (IOException expected) {
                    // the other side closed or went silent: the point is what it answered with
                }
            }
            assertThat(refused.get(20, java.util.concurrent.TimeUnit.SECONDS)).isInstanceOf(MseHandshake.MseException.class)
                    .hasMessageContaining("no crypto method we accept");
        }
    }

    @Test
    void theModesDisabledCannotRunTheHandshake() {
        assertThatThrownBy(() -> MseHandshake.initiate(new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(), SKEY, EncryptionMode.DISABLED))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void twoOfOurEndpointsAgreeOverRealSocketsAndNothingReadableCrossesTheWire() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<byte[]> serverSaw = new CompletableFuture<>();
            CompletableFuture<Void> serverDone = CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    MseHandshake.Channel channel = MseHandshake.respond(socket.getInputStream(),
                            socket.getOutputStream(), new byte[0], List.of(SKEY), EncryptionMode.FORCED, null);
                    byte[] message = channel.in().readNBytes(40);
                    serverSaw.complete(message);
                    channel.out().write(message);
                    channel.out().flush();
                } catch (IOException e) {
                    serverSaw.completeExceptionally(e);
                }
            });
            ByteArrayOutputStream sentOnWire = new ByteArrayOutputStream();
            try (Socket socket = new Socket("127.0.0.1", server.getLocalPort())) {
                OutputStream spy = new OutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        sentOnWire.write(b);
                        socket.getOutputStream().write(b);
                    }

                    @Override
                    public void write(byte[] buffer, int offset, int length) throws IOException {
                        sentOnWire.write(buffer, offset, length);
                        socket.getOutputStream().write(buffer, offset, length);
                    }
                };
                InputStream in = socket.getInputStream();
                MseHandshake.Channel channel = MseHandshake.initiate(in, spy, SKEY, EncryptionMode.FORCED);
                byte[] text = "BitTorrent protocol is readable plaintext".substring(0, 40)
                        .getBytes(StandardCharsets.US_ASCII);

                channel.out().write(text);
                channel.out().flush();

                assertThat(serverSaw.get()).isEqualTo(text);
                assertThat(channel.in().readNBytes(40)).isEqualTo(text);
                assertThat(new String(sentOnWire.toByteArray(), StandardCharsets.ISO_8859_1))
                        .doesNotContain("BitTorrent protocol");
            }
            serverDone.get();
        }
    }
}
