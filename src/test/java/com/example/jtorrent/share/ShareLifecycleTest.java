package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Pause, resume, remove, expiry and coming back after a restart. */
@Timeout(120)
class ShareLifecycleTest {

    @TempDir
    Path tempDir;

    private Path stateDir;
    private Path data;
    private Config config;
    private TorrentSessionManager sessions;
    private ManualPeriodic periodic;
    private ExecutorService executor;
    private ShareService service;
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2030-01-01T00:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        stateDir = Files.createDirectories(tempDir.resolve("state"));
        data = tempDir.resolve("data.bin");
        Files.write(data, "some shared bytes ".repeat(5000).getBytes(StandardCharsets.UTF_8));
        config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(stateDir.toString());
        start();
    }

    private void start() {
        sessions = new TorrentSessionManager(config);
        periodic = new ManualPeriodic();
        executor = Executors.newSingleThreadExecutor();
        service = new ShareService(sessions, config, periodic, clock, executor);
    }

    @AfterEach
    void tearDown() {
        sessions.shutdown();
        executor.shutdownNow();
    }

    private Share share() throws Exception {
        return service.createShare(data, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
    }

    @Test
    void pausingStopsServingKeepsTheShareAndResumingServesAgain() throws Exception {
        Share share = share();

        service.pause(share.infoHash());

        assertThat(share.status()).isEqualTo(ShareStatus.PAUSED);
        assertThat(sessions.getSession(share.infoHash()).isRunning()).isFalse();
        assertThat(service.shares()).containsExactly(share);

        service.resume(share.infoHash());

        assertThat(share.status()).isEqualTo(ShareStatus.SHARING);
        assertThat(sessions.getSession(share.infoHash())).isNotNull();
    }

    @Test
    void removingAShareForgetsItAndLeavesTheUsersFileAlone() throws Exception {
        Share share = share();

        service.unshare(share.infoHash());

        assertThat(service.shares()).isEmpty();
        assertThat(sessions.getSession(share.infoHash())).isNull();
        assertThat(share.torrentFile()).doesNotExist();
        assertThat(data).exists();
    }

    @Test
    void aShareStopsWhenItsDatePasses() throws Exception {
        Share share = share();
        service.setTerms(share.infoHash(), new ShareTerms(now.get().plusSeconds(3600), 0));

        now.set(now.get().plusSeconds(3599));
        service.checkNow();
        assertThat(share.status()).as("one second before").isEqualTo(ShareStatus.SHARING);

        now.set(now.get().plusSeconds(1));
        service.checkNow();
        assertThat(share.status()).as("at the moment").isEqualTo(ShareStatus.EXPIRED);
        assertThat(sessions.getSession(share.infoHash()).isRunning()).isFalse();
    }

    @Test
    void anExpiredShareCanBeResumedAndThenHasNoLimit() throws Exception {
        Share share = share();
        service.setTerms(share.infoHash(), new ShareTerms(now.get().plusSeconds(10), 0));
        now.set(now.get().plusSeconds(11));
        service.checkNow();

        service.resume(share.infoHash());
        service.checkNow();

        assertThat(share.status()).isEqualTo(ShareStatus.SHARING);
        assertThat(share.terms()).isEqualTo(ShareTerms.NONE);
    }

    @Test
    void aShareStopsAfterTheNumberOfFinishedRecipientsYouAllowed() throws Exception {
        Share share = share();
        service.setTerms(share.infoHash(), new ShareTerms(null, 2));

        share.finishedBy().add("198.51.100.1");
        service.checkNow();
        assertThat(share.status()).as("one of two").isEqualTo(ShareStatus.SHARING);

        share.finishedBy().add("198.51.100.2");
        service.checkNow();
        assertThat(share.status()).as("two of two").isEqualTo(ShareStatus.EXPIRED);
    }

    @Test
    void aChangedFileCannotBeResumed() throws Exception {
        Share share = share();
        service.pause(share.infoHash());
        Files.writeString(data, "different now", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> service.resume(share.infoHash())).isInstanceOf(IOException.class)
                .hasMessageContaining("changed");
        assertThat(share.status()).isEqualTo(ShareStatus.CONTENT_CHANGED);
    }

    @Test
    void sharesAndTheirLimitsAreStillThereAfterARestartAndPausedStaysPaused() throws Exception {
        Share live = share();
        Path second = tempDir.resolve("second.bin");
        Files.write(second, "another file ".repeat(4000).getBytes(StandardCharsets.UTF_8));
        Share paused = service.createShare(second, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
        service.setTerms(live.infoHash(), new ShareTerms(now.get().plusSeconds(500), 3));
        service.pause(paused.infoHash());
        tearDown();

        start();

        assertThat(service.shares()).extracting(Share::infoHash).containsExactlyInAnyOrder(live.infoHash(),
                paused.infoHash());
        Share again = service.shares().stream().filter(s -> s.infoHash().equals(live.infoHash())).findFirst().get();
        assertThat(again.status()).isEqualTo(ShareStatus.SHARING);
        assertThat(again.terms()).isEqualTo(new ShareTerms(now.get().plusSeconds(500), 3));
        assertThat(sessions.getSession(live.infoHash())).as("served again").isNotNull();
        Share stillPaused = service.shares().stream().filter(s -> s.infoHash().equals(paused.infoHash())).findFirst()
                .get();
        assertThat(stillPaused.status()).isEqualTo(ShareStatus.PAUSED);
        assertThat(sessions.getSession(paused.infoHash())).as("a paused share is not started").isNull();
    }

    @Test
    void aPrivateShareKeepsItsKeyAndItsEncryptedCopyAcrossARestartAndRemovingItDeletesTheCopy() throws Exception {
        Share share = service.createShare(data, ShareOptions.encrypted(), null).result().get(60, TimeUnit.SECONDS);
        byte[] key = share.contentKey();
        Path cache = share.cache();
        assertThat(cache).isDirectory();
        tearDown();

        start();

        Share again = service.shares().get(0);
        assertThat(again.isPrivate()).isTrue();
        assertThat(again.contentKey()).isEqualTo(key);
        assertThat(again.cache()).isEqualTo(cache);
        assertThat(sessions.getSession(again.infoHash()).isPrivateShare()).as("served as a private share").isTrue();
        assertThat(service.info(again.infoHash()).toJson()).containsEntry("private", true);

        service.unshare(again.infoHash());

        assertThat(cache).as("the encrypted copy goes with the share").doesNotExist();
        assertThat(data).exists();
    }
}
