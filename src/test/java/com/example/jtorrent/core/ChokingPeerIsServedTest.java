package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FreePorts;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A peer that lets us in only after it got something from us: tit for tat works only if we serve it while we wait. */
@Timeout(60)
class ChokingPeerIsServedTest {

    private static final int PIECE = 16384;

    @Test
    void aPeerThatGivesOnlyAfterItGotSomethingIsServedWhileItStillChokesUs(@TempDir Path dir) throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800);
                ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            tracker.returningPeers(new InetSocketAddress(server.getInetAddress(), server.getLocalPort()));
            server.setSoTimeout(20_000);
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(dir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            byte[] damaged = fixture.content.clone();
            damaged[2 * PIECE + 5] ^= 0x55;
            Path out = Files.createDirectories(dir.resolve("out"));
            Files.write(out.resolve("payload.bin"), damaged);
            Config config = new Config();
            config.setPort(FreePorts.next());
            config.setStateDirectory(dir.resolve("state").toString());
            config.setDhtEnabled(false);
            config.setLsdEnabled(false);
            config.setUpnpEnabled(false);
            config.setEncryption(com.example.jtorrent.encryption.EncryptionMode.DISABLED);
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                    Logger.getLogger("swap"), new ManualPeriodic()); // no choke round ever runs
            session.setFallbackTrackersEnabled(false);

            try (RunningSession running = new RunningSession(session); Socket socket = server.accept()) {
                socket.setSoTimeout(20_000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream to = new DataOutputStream(socket.getOutputStream());
                in.readFully(new byte[68]);
                to.writeByte(19);
                to.write("BitTorrent protocol".getBytes(StandardCharsets.US_ASCII));
                to.write(new byte[8]);
                to.write(fixture.torrent.infoHash());
                to.write("-XX0001-abcdefghijkl".getBytes(StandardCharsets.US_ASCII));
                send(to, 5, new byte[] {(byte) 0xf0});
                send(to, 2, new byte[0]);

                boolean gotSomething = false;
                boolean gave = false;
                while (!gave) {
                    int length = in.readInt();
                    if (length == 0) {
                        continue;
                    }
                    int type = in.readUnsignedByte();
                    ByteBuffer body = ByteBuffer.wrap(in.readNBytes(length - 1));
                    if (type == 1) {
                        send(to, 6, ByteBuffer.allocate(12).putInt(0).putInt(0).putInt(PIECE).array());
                    } else if (type == 7) {
                        assertThat(Arrays.copyOfRange(body.array(), 8, body.limit()))
                                .isEqualTo(Arrays.copyOf(fixture.content, PIECE));
                        gotSomething = true;
                        send(to, 1, new byte[0]);
                    } else if (type == 6) {
                        assertThat(gotSomething).as("nothing is asked of us before we let it in").isTrue();
                        assertThat(body.getInt()).isEqualTo(2);
                        send(to, 7, ByteBuffer.allocate(8 + PIECE).putInt(2).putInt(0)
                                .put(fixture.content, 2 * PIECE, PIECE).array());
                        gave = true;
                    }
                }
                Awaitility.await().until(session::isComplete);
                assertThat(running.failure()).isNull();
            }
        }
    }

    private static void send(DataOutputStream out, int type, byte[] body) throws Exception {
        out.writeInt(1 + body.length);
        out.writeByte(type);
        out.write(body);
        out.flush();
    }
}
