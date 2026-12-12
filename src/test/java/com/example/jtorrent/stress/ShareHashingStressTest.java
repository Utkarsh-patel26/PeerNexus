package com.example.jtorrent.stress;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.share.Progress;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareService;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Sharing a 2 GiB file hashes it in constant memory, reports steady progress and copies nothing. */
class ShareHashingStressTest {

    private static final long SIZE = 2L * 1024 * 1024 * 1024;
    private static final long HEAP_GROWTH_LIMIT = 96L * 1024 * 1024;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(600)
    void aTwoGigabyteSparseFileIsHashedWithBoundedHeapAndMonotonicProgress() throws Exception {
        Path file = tempDir.resolve("sparse.bin");
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(SIZE);
        }
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentSessionManager sessions = new TorrentSessionManager(config);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            ShareService service = new ShareService(sessions, config, new ManualPeriodic(), Clock.systemUTC(),
                    executor);
            Runtime runtime = Runtime.getRuntime();
            System.gc();
            long baseline = runtime.totalMemory() - runtime.freeMemory();
            long[] peak = {0};
            List<Long> done = new ArrayList<>();

            Share share = service.createShare(file, ShareOptions.defaults(), (Progress p) -> {
                done.add(p.done());
                peak[0] = Math.max(peak[0], runtime.totalMemory() - runtime.freeMemory());
            }).result().get(500, TimeUnit.SECONDS);

            assertThat(done).as("progress reports").hasSizeGreaterThan(100).isSorted();
            assertThat(done.get(done.size() - 1)).isEqualTo(SIZE);
            assertThat(peak[0] - baseline).as("heap growth while hashing 2 GiB").isLessThan(HEAP_GROWTH_LIMIT);
            assertThat(share.totalBytes()).isEqualTo(SIZE);
            assertThat(Files.size(file)).isEqualTo(SIZE);
            try (var walk = Files.walk(Path.of(config.getStateDirectory()))) {
                long kept = walk.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
                assertThat(kept).as("bytes kept in the state directory").isLessThan(1024 * 1024);
            }
        } finally {
            sessions.shutdown();
            executor.shutdownNow();
        }
    }
}
