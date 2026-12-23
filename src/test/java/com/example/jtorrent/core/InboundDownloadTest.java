package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FreePorts;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Somebody who connects to us and has what we lack is downloaded from, like the peers we connect to ourselves. */
@Timeout(60)
class InboundDownloadTest {

    private static final int PIECE = 32768;

    @Test
    void theOnlySeederIsOneThatDialledUs(@TempDir Path dir) throws Exception {
        Config config = new Config();
        config.setListenAddress("127.0.0.1");
        config.setPort(FreePorts.next());
        config.setStateDirectory(dir.resolve("state").toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(dir.resolve("src")),
                new long[] {200_000, 25_001}, PIECE, "http://127.0.0.1:1/announce");
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                Files.createDirectories(dir.resolve("out")), config, Logger.getLogger("inbound"), new ManualPeriodic());
        session.setFallbackTrackersEnabled(false);
        try (RunningSession running = new RunningSession(session);
                Socket socket = connectWhenReady(session, config.getPort())) {
            socket.setSoTimeout(20_000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeByte(19);
            out.write("BitTorrent protocol".getBytes(StandardCharsets.US_ASCII));
            out.write(new byte[8]);
            out.write(session.getTorrentFile().infoHash());
            out.write("-XX0001-abcdefghijkl".getBytes(StandardCharsets.US_ASCII));
            in.readFully(new byte[68]);

            byte[] all = fixture.content;
            int pieces = (all.length + PIECE - 1) / PIECE;
            byte[] bitfield = new byte[(pieces + 7) / 8];
            for (int i = 0; i < pieces; i++) {
                bitfield[i / 8] |= (byte) (0x80 >> (i % 8));
            }
            send(out, 5, bitfield);

            List<Integer> heard = new ArrayList<>();
            boolean open = false;
            while (!heard.contains(3)) {
                int length = in.readInt();
                if (length == 0) {
                    continue;
                }
                int type = in.readUnsignedByte();
                byte[] body = in.readNBytes(length - 1);
                heard.add(type);
                if (type == 2) {
                    assertThat(session.getActivePeersSnapshot()).as("in the list once").hasSize(1);
                    open = true;
                    send(out, 1, new byte[0]);
                } else if (type == 6) {
                    assertThat(open).as("asked only after it was let in").isTrue();
                    java.nio.ByteBuffer request = java.nio.ByteBuffer.wrap(body);
                    int piece = request.getInt();
                    int offset = request.getInt();
                    int size = request.getInt();
                    out.writeInt(9 + size);
                    out.writeByte(7);
                    out.writeInt(piece);
                    out.writeInt(offset);
                    out.write(all, piece * PIECE + offset, size);
                    out.flush();
                }
            }

            assertThat(session.getCompletedPiecesSnapshot().cardinality()).isEqualTo(pieces);
            assertThat(session.getActivePeersSnapshot()).as("it stays connected, once in the list").hasSize(1);
            assertThat(running.failure()).isNull();
        }
    }

    private static Socket connectWhenReady(TorrentSession session, int port) throws Exception {
        Awaitility.await().until(session::isAcceptingPeers);
        return new Socket(InetAddress.getLoopbackAddress(), port);
    }

    private static void send(DataOutputStream out, int type, byte[] body) throws Exception {
        out.writeInt(1 + body.length);
        out.writeByte(type);
        out.write(body);
        out.flush();
    }
}
