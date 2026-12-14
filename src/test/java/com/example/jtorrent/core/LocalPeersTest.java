package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalPeersTest {

    @TempDir
    Path tempDir;

    private TorrentSession session() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, 16384,
                "http://127.0.0.1:1/announce");
        Config config = new Config();
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                Logger.getLogger("local-peers"), new ManualPeriodic());
    }

    @Test
    void aBannedAddressOrPortZeroIsNotTakenAndTheListIsBounded() throws Exception {
        TorrentSession session = session();
        session.banPeer("192.168.1.66");

        session.addLocalPeer(new InetSocketAddress("192.168.1.66", 6881));
        session.addLocalPeer(new InetSocketAddress("192.168.1.67", 0));
        for (int i = 0; i < 500; i++) {
            session.addLocalPeer(new InetSocketAddress("10.1." + (i / 250) + "." + (i % 250), 6881));
        }

        assertThat(session.getLocalPeers()).hasSize(64)
                .noneMatch(p -> p.getAddress().getHostAddress().equals("192.168.1.66"))
                .noneMatch(p -> p.getPort() == 0);
    }
}
