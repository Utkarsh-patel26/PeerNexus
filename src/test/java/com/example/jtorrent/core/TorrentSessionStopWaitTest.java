package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A session that is stopped while it is still starting goes on with its start until it notices; whoever removes its
 * files must be able to wait for that to be over, or the start puts files back after they were deleted.
 */
@Timeout(60)
class TorrentSessionStopWaitTest {

    @TempDir
    Path tempDir;

    private TorrentSession session() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                new long[] {20_000, 20_000}, 16384, "http://127.0.0.1:1/announce");
        return new TorrentSession(fixture.torrentPath.toUri(), Files.createDirectories(tempDir.resolve("out")), config,
                Logger.getLogger("stopwait"), new ManualPeriodic());
    }

    @Test
    void aSessionThatWasNeverStartedHasNothingToWaitFor() throws Exception {
        assertThat(session().awaitStartFinished(0, TimeUnit.MILLISECONDS)).isTrue();
    }

    @Test
    void aSessionStillInItsStartIsWaitedForUntilItHasReturned() throws Exception {
        TorrentSession session = session();
        session.holdForFileSelection(true); // the start waits here for the choice of files
        Thread starter = new Thread(() -> {
            try {
                session.start();
            } catch (Exception e) {
                // the stop below ends it
            }
        }, "session-start");
        starter.start();
        await().atMost(Duration.ofSeconds(20)).until(session::isAwaitingFileSelection);

        assertThat(session.awaitStartFinished(200, TimeUnit.MILLISECONDS)).as("still starting").isFalse();

        session.stop();

        assertThat(session.awaitStartFinished(20, TimeUnit.SECONDS)).as("the start has returned").isTrue();
        starter.join(10_000); // the thread ends a moment after the start returned
        assertThat(starter.isAlive()).isFalse();
    }
}
