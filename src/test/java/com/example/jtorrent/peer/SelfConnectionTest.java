package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A node that dials its own address (the DHT or a tracker handed it back) finds out in the handshake and stops. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SelfConnectionTest {

    private static final byte[] HASH = new byte[20];
    private static final byte[] ME = "-PN0100-selfselfself".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] OTHER = "-PN0100-otherotherot".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private static CompletableFuture<PeerConnection> acceptOne(ServerSocket server, byte[] peerId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                Socket socket = server.accept();
                PeerConnection accepted = new PeerConnection(HASH, peerId);
                accepted.accept(socket, 10_000);
                accepted.handshake();
                return accepted;
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    @Test
    void aHandshakeThatCarriesOurOwnPeerIdIsRefusedOnBothSides() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<PeerConnection> inbound = acceptOne(server, ME);
            PeerConnection outbound = new PeerConnection(HASH, ME);
            outbound.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 5_000);

            assertThatThrownBy(outbound::handshake).isInstanceOf(IOException.class).hasMessageContaining("ourselves");
            assertThat(inbound).failsWithin(10, TimeUnit.SECONDS).withThrowableThat()
                    .withMessageContaining("ourselves");
        }
    }

    @Test
    void anotherPeerIdIsAccepted() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<PeerConnection> inbound = acceptOne(server, OTHER);
            PeerConnection outbound = new PeerConnection(HASH, ME);
            outbound.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 5_000);
            outbound.handshake();

            assertThat(outbound.remotePeerId()).isEqualTo(OTHER);
            assertThat(inbound.get(10, TimeUnit.SECONDS).remotePeerId()).isEqualTo(ME);
        }
    }
}
