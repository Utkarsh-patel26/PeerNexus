package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.persistence.DownloadList;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Files wanted by two PeerNexus processes, and by two torrents after a restart. */
@Timeout(60)
class DestinationClaimsTest {

    @TempDir
    Path temporary;

    /** A second process: claims a file, says so, and holds it until it is told to stop or is killed. */
    public static final class Holder {
        public static void main(String[] args) throws Exception {
            try {
                new PayloadReservations().new Claim().reserve(Path.of(args[0]),
                        List.of(new FileEntry("payload.bin", 1)), args[1].equals("writes"));
                System.out.println("HELD");
            } catch (DestinationClaims.Taken taken) {
                System.out.println("TAKEN");
            }
            System.in.read();
        }
    }

    private Process hold(String mode, String expected) throws Exception {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx64m",
                "-D" + DestinationClaims.DIRECTORY + "=" + System.getProperty(DestinationClaims.DIRECTORY),
                "-cp", System.getProperty("java.class.path"), Holder.class.getName(), temporary.toString(), mode)
                .redirectErrorStream(true).start();
        var output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        StringBuilder all = new StringBuilder();
        for (String line = output.readLine(); line != null; line = output.readLine()) {
            all.append(line).append('\n');
            if (line.equals("HELD") || line.equals("TAKEN")) {
                break;
            }
        }
        assertThat(all.toString()).endsWith(expected + "\n");
        return process;
    }

    private static void kill(Process process) throws Exception {
        process.destroyForcibly().waitFor();
    }

    @Test
    void aWriterKeepsOtherProcessesOutUntilItReleasesOrDies() throws Exception {
        var files = List.of(new FileEntry("payload.bin", 1));
        var mine = new PayloadReservations().new Claim();
        mine.reserve(temporary, files);
        kill(hold("writes", "TAKEN"));
        kill(hold("reads", "TAKEN"));
        mine.release();

        Process other = hold("writes", "HELD");
        try {
            var refused = new PayloadReservations().new Claim();
            assertThatThrownBy(() -> refused.reserve(temporary, files)).isInstanceOf(DestinationClaims.Taken.class)
                    .hasMessageContaining("Another PeerNexus process is using payload.bin");
            assertThatCode(() -> refused.reserve(temporary, List.of(new FileEntry("another.bin", 1))))
                    .doesNotThrowAnyException();
            kill(other);
            await().atMost(Duration.ofSeconds(5)).untilAsserted(
                    () -> assertThatCode(() -> refused.reserve(temporary, files)).doesNotThrowAnyException());
            refused.release();
        } finally {
            kill(other);
        }
    }

    @Test
    void processesMaySeedTheSameFilesButNeitherMayWriteThem() throws Exception {
        var files = List.of(new FileEntry("payload.bin", 1));
        var mine = new PayloadReservations().new Claim();
        mine.reserve(temporary, files, false);
        Process other = hold("reads", "HELD");
        try {
            assertThatThrownBy(() -> mine.reserve(temporary, files)).isInstanceOf(DestinationClaims.Taken.class);
        } finally {
            kill(other);
            mine.release();
        }
    }

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setTransport("tcp");
        config.setStateDirectory(Files.createDirectories(temporary.resolve("state")).toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setSeedAfterComplete(false);
        return config;
    }

    @Test
    void aPausedTorrentStillOwnsItsFilesAfterARestart() throws Exception {
        Path output = Files.createDirectory(temporary.resolve("out"));
        Path payload = output.resolve("payload.bin");
        var list = new DownloadList(temporary.resolve("downloads.json"));
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture first = TorrentFixture.create(Files.createDirectory(temporary.resolve("first")),
                    2, 16384, tracker.announceUrl());
            TorrentFixture second = TorrentFixture.create(Files.createDirectory(temporary.resolve("second")),
                    4, 16384, tracker.announceUrl(), 77);
            TorrentSessionManager before = new TorrentSessionManager(config());
            try (FakeSeeder seeder = new FakeSeeder(first.torrent.infoHash(), first.content, 16384)) {
                tracker.returningPeers(seeder.address());
                String hash = before.addTorrent(first.torrentPath.toString(), output.toString());
                before.startTorrent(hash);
                await().atMost(Duration.ofSeconds(15)).until(() -> before.getSession(hash).isComplete()
                        && !before.getSession(hash).isRunning());
            } finally {
                before.shutdown();
            }

            // the intruder is first in the list and starts by itself
            String owner = first.torrent.infoHashHex();
            String intruder = second.torrent.infoHashHex();
            list.put(intruder, new DownloadList.Entry("file", second.torrentPath.toString(), output.toString()));
            list.put(owner, new DownloadList.Entry("file", first.torrentPath.toString(), output.toString(),
                    true, false));
            TorrentSessionManager after = new TorrentSessionManager(config());
            try (FakeSeeder seeder = new FakeSeeder(second.torrent.infoHash(), second.content, 16384)) {
                tracker.returningPeers(seeder.address());
                after.setDownloadList(list);
                assertThat(after.restoreDownloads()).isEqualTo(2);
                TorrentSession refused = after.getSession(intruder);
                await().atMost(Duration.ofSeconds(15)).until(() -> refused.getStorageError() != null);
                assertThat(refused.getStorageError()).contains("Another torrent owns payload.bin");
                assertThat(Files.readAllBytes(payload)).isEqualTo(first.content);

                after.removeTorrent(owner);
                after.startTorrent(intruder);
                await().atMost(Duration.ofSeconds(15)).until(refused::isComplete);
                assertThat(Files.readAllBytes(payload)).isEqualTo(second.content);
            } finally {
                after.shutdown();
            }
        }
    }
}
