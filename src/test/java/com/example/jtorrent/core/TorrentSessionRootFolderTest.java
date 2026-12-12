package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A file system that lists the folder of a download under another Unicode form of its name is still the same folder. */
@Timeout(120)
class TorrentSessionRootFolderTest {

    private static final String NFC = Normalizer.normalize("café 日本", Normalizer.Form.NFC);
    private static final String NFD = Normalizer.normalize(NFC, Normalizer.Form.NFD);

    @TempDir
    Path tempDir;

    @Test
    void theFilesGoIntoTheFolderTheSystemListsEvenIfItsNameIsInAnotherUnicodeForm() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                new long[] {40_000, 25_001}, 16384, "http://127.0.0.1:1/announce", NFC);
        Path out = Files.createDirectories(tempDir.resolve("out"));
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                Logger.getLogger("root"), new ManualPeriodic());
        session.setFolderLister(directory -> List.of(NFD));

        try (RunningSession running = new RunningSession(session)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> Files.exists(out.resolve(NFD).resolve("a.bin")));

            assertThat(running.failure()).isNull();
        }
        try (var entries = Files.list(out)) {
            assertThat(entries.map(p -> p.getFileName().toString()).toList())
                    .as("one folder, named the way the file system lists it").containsExactly(NFD);
        }
    }
}
