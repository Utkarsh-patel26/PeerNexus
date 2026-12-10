package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.PexManager;
import com.example.jtorrent.support.TorrentFixture;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** One persisted ban list per state directory, shared by every session, the settings and the discovery filters. */
@Timeout(60)
class IPBanlistSharingTest {

    @TempDir
    Path tempDir;

    private Config config(String name) throws Exception {
        Config config = new Config();
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name)).toString());
        return config;
    }

    private static File resource(String name) throws Exception {
        return new File(IPBanlistSharingTest.class.getResource("/blocklists/" + name).toURI());
    }

    @Test
    void sameStateDirectoryMeansTheSameListAndADifferentOneAnotherList() throws Exception {
        Config a = config("a");
        Config b = config("b");

        assertThat(IPBanlistManager.forConfig(a)).isSameAs(IPBanlistManager.forConfig(a));
        assertThat(IPBanlistManager.forConfig(a)).isNotSameAs(IPBanlistManager.forConfig(b));
    }

    @Test
    void bansMadeThroughOneSessionAreSeenByAnotherAndSavedInTheStateDirectory() throws Exception {
        Config config = config("state");
        IPBanlistManager.forConfig(config).banIP("192.0.2.77");

        assertThat(IPBanlistManager.forConfig(config).isBanned("192.0.2.77")).isTrue();
        assertThat(Files.readAllLines(tempDir.resolve("state").resolve("banlist.txt"))).contains("192.0.2.77");
    }

    @Test
    void theBlocklistFromTheSettingsIsLoadedOnceWhenTheListIsFirstUsed() throws Exception {
        Config config = config("blocklist");
        config.setBlocklistPath(resource("p2p.txt").getAbsolutePath());

        IPBanlistManager first = IPBanlistManager.forConfig(config);
        int entries = first.getBanCount();
        IPBanlistManager.forConfig(config);

        assertThat(first.isBanned("1.2.3.99")).isTrue();
        assertThat(entries).isEqualTo(3);
        assertThat(IPBanlistManager.forConfig(config).getBanCount()).as("not loaded again").isEqualTo(3);
    }

    @Test
    void theBlocklistPathSurvivesTheConfigFileRoundTripEvenWithWindowsBackslashes() {
        Config config = new Config();
        config.setBlocklistPath("C:\\Users\\me\\lists\\ipfilter.dat");

        Config reloaded = Config.fromJson(config.toJson());

        assertThat(reloaded.getBlocklistPath()).isEqualTo("C:\\Users\\me\\lists\\ipfilter.dat");
        assertThat(config.copy().getBlocklistPath()).isEqualTo("C:\\Users\\me\\lists\\ipfilter.dat");
        assertThat(new Config().getBlocklistPath()).isEmpty();
    }

    @Test
    void peerExchangeResultsDropBannedAddresses() {
        IPBanlistManager banlist = new IPBanlistManager();
        banlist.banIP("203.0.113.5");
        PexManager pex = new PexManager();
        pex.setBanlist(banlist);

        List<InetSocketAddress> fresh = pex.handlePexMessage(new PexManager.PexMessage(
                List.of(new InetSocketAddress("203.0.113.5", 6881), new InetSocketAddress("203.0.113.6", 6881)),
                List.of()));

        assertThat(fresh).containsExactly(new InetSocketAddress("203.0.113.6", 6881));
        assertThat(pex.getKnownPeers()).doesNotContain(new InetSocketAddress("203.0.113.5", 6881));
    }

    @Test
    void theSessionManagerBansAcrossTorrentsImportsListsAndKeepsThePathInTheConfig() throws Exception {
        Config config = config("manager");
        config.setDhtEnabled(false);
        config.setPort(TorrentFixture.freePort());
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try {
            assertThat(manager.banPeer("198.51.100.4")).as("no live connections to close").isZero();
            int imported = manager.importBlocklist(resource("emule.dat"));

            assertThat(imported).isEqualTo(2);
            assertThat(manager.getBanlist()).isSameAs(IPBanlistManager.forConfig(config));
            assertThat(manager.getBanlist().isBanned("198.51.100.4")).isTrue();
            assertThat(manager.getBanlist().isBanned("1.2.3.4")).isTrue();
            assertThat(config.getBlocklistPath()).isEqualTo(resource("emule.dat").getAbsolutePath());
        } finally {
            manager.shutdown();
        }
    }
}
