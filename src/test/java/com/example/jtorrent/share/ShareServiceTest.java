package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(120)
class ShareServiceTest {

    @TempDir
    Path tempDir;

    private Path stateDir;
    private Config config;
    private TorrentSessionManager sessions;
    private ManualPeriodic periodic;
    private ExecutorService executor;
    private ShareService service;

    @BeforeEach
    void setUp() throws Exception {
        stateDir = Files.createDirectories(tempDir.resolve("state"));
        config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(stateDir.toString());
        sessions = new TorrentSessionManager(config);
        periodic = new ManualPeriodic();
        executor = Executors.newSingleThreadExecutor();
        service = new ShareService(sessions, config, periodic, Clock.systemUTC(), executor);
    }

    @AfterEach
    void tearDown() {
        service.close();
        sessions.shutdown();
        executor.shutdownNow();
    }

    @Test
    void closingTheServiceCancelsItsFileChecksAndRejectsNewJobs() {
        assertThat(periodic.scheduledCount()).isEqualTo(1);

        service.close();
        service.close();

        assertThat(periodic.scheduledCount()).isZero();
        assertThatThrownBy(() -> service.createShare(tempDir.resolve("later.bin"), ShareOptions.defaults(), null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void closingCompletesQueuedJobsEvenIfTheExecutorNeverRunsThem() {
        var tasks = new ArrayList<Runnable>();
        var pending = new ShareService(sessions, config, periodic, Clock.systemUTC(), tasks::add);
        ShareJob job = pending.createShare(tempDir.resolve("queued.bin"), ShareOptions.defaults(), null);
        pending.close();
        assertThat(job.result().isCancelled()).isTrue();
        assertThat(job.isCancelled()).isTrue();
        tasks.get(0).run();
        assertThat(pending.shares()).isEmpty();
    }

    @Test
    void simultaneousCopiesPublishOneIntactShare() throws Exception {
        Path file = tempDir.resolve("parallel.bin");
        fillRandom(file, 1024 * 1024, 41);
        try (var pool = Executors.newFixedThreadPool(2);
             var parallel = new ShareService(sessions, config, periodic, Clock.systemUTC(), pool)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.function.Consumer<Progress> together = progress -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            ShareJob first = parallel.createShare(file, ShareOptions.defaults(), together);
            ShareJob second = parallel.createShare(file, ShareOptions.defaults(), together);
            int rejected = 0;
            for (ShareJob job : List.of(first, second)) {
                try {
                    job.result().get(30, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).hasMessageContaining("already");
                    rejected++;
                }
            }
            assertThat(rejected).isOne();
            assertThat(parallel.shares()).hasSize(1);
            Share published = parallel.shares().get(0);
            assertThat(TorrentFile.parse(published.torrentFile().toFile()).infoHashHex()).isEqualTo(published.infoHash());
            assertThat(sessions.getSession(published.infoHash())).isNotNull();
        }
    }

    @Test
    void closingDuringHashingLeavesNoShareRegistered() throws Exception {
        Path file = tempDir.resolve("closing.bin");
        fillRandom(file, 2L * 1024 * 1024, 41);

        ShareJob job = service.createShare(file, ShareOptions.defaults(), progress -> service.close());

        assertThatThrownBy(() -> job.result().get(15, TimeUnit.SECONDS)).isInstanceOf(CancellationException.class);
        assertThat(service.shares()).isEmpty();
        assertThat(Files.exists(stateDir.resolve("shares"))).isFalse();
    }

    private static void fillRandom(Path file, long length, long seed) throws Exception {
        Random random = new Random(seed);
        byte[] block = new byte[1 << 20];
        try (var out = Files.newOutputStream(file)) {
            for (long done = 0; done < length; done += block.length) {
                random.nextBytes(block);
                out.write(block, 0, (int) Math.min(block.length, length - done));
            }
        }
    }

    private Share share(Path path) throws Exception {
        return service.createShare(path, ShareOptions.defaults(), null).result().get(60, TimeUnit.SECONDS);
    }

    private long sizeOfTree(Path dir) throws Exception {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
        }
    }

    @Test
    void aFiftyMegabyteFileIsSharedWithHashesAnIndependentComputationAgreesWith() throws Exception {
        Path file = tempDir.resolve("movie.bin");
        fillRandom(file, 50L * 1024 * 1024, 42);

        Share share = share(file);

        assertThat(share.infoHash()).hasSize(40);
        assertThat(share.status()).isEqualTo(ShareStatus.SHARING);
        TorrentFile torrent = TorrentFile.parse(share.torrentFile().toFile());
        assertThat(torrent.pieceLength()).as("50 MiB / 1500 rounded up to a power of two").isEqualTo(65536);
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] block = Files.readAllBytes(file);
        assertThat(torrent.pieces()).hasSize((int) Math.ceil(block.length / 65536.0));
        for (int i = 0; i < torrent.pieces().size(); i++) {
            sha1.update(block, i * 65536, Math.min(65536, block.length - i * 65536));
            assertThat(torrent.pieces().get(i)).as("piece " + i).isEqualTo(sha1.digest());
        }
        assertThat(torrent.infoHashHex()).isEqualTo(share.infoHash());
    }

    @Test
    void theDataIsNeverCopiedAndTheSessionServesItFromWhereItIs() throws Exception {
        Path file = tempDir.resolve("data").resolve("big.bin");
        Files.createDirectories(file.getParent());
        fillRandom(file, 8L * 1024 * 1024, 1);
        FileTime before = Files.getLastModifiedTime(file);

        Share share = share(file);

        assertThat(sizeOfTree(stateDir)).as("everything kept in the state directory").isLessThan(256 * 1024);
        assertThat(sizeOfTree(tempDir) - file.toFile().length()).as("nothing but the original and small state")
                .isLessThan(256 * 1024);
        assertThat(Files.getLastModifiedTime(file)).isEqualTo(before);
        TorrentSession session = sessions.getSession(share.infoHash());
        assertThat(session).isNotNull();
        assertThat(session.getContentDirectory()).isEqualTo(file.getParent());
        await().atMost(Duration.ofSeconds(30)).until(session::isComplete);
        await().atMost(Duration.ofSeconds(30)).until(session::isRunning);
    }

    @Test
    void aFolderKeepsNestedPathsUnicodeNamesAndEmptyFilesAndIsServedFromItsOwnFolder() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("docs").resolve("Trip ünï 日本"));
        Files.write(Files.createDirectories(root.resolve("a/b")).resolve("deep.bin"), new byte[40_000]);
        Files.write(root.resolve("名前.txt"), "hello".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("empty.dat"), new byte[0]);
        Files.createDirectories(root.resolve("hollow"));

        Share share = share(root);

        TorrentFile torrent = TorrentFile.parse(share.torrentFile().toFile());
        assertThat(torrent.name()).isEqualTo("Trip ünï 日本");
        List<String> paths = new ArrayList<>();
        for (FileEntry entry : torrent.files()) {
            paths.add(entry.path().replace('\\', '/') + ":" + entry.length());
        }
        assertThat(paths).containsExactlyInAnyOrder("a/b/deep.bin:40000", "名前.txt:5", "empty.dat:0");
        assertThat(share.warnings()).anyMatch(w -> w.contains("hollow"));
        TorrentSession session = sessions.getSession(share.infoHash());
        // the session picks its layout when its thread starts, so wait for that instead of asking at once
        await().atMost(Duration.ofSeconds(30)).untilAsserted(
                () -> assertThat(session.getContentDirectory()).isEqualTo(root));
        await().atMost(Duration.ofSeconds(30)).until(session::isComplete);
        assertThat(root.resolve("hollow")).isDirectory();
    }

    @Test
    void cancellingWhileHashingLeavesNothingBehind() throws Exception {
        Path file = tempDir.resolve("big.bin");
        fillRandom(file, 20L * 1024 * 1024, 3);
        ShareJob[] holder = new ShareJob[1];

        holder[0] = service.createShare(file, ShareOptions.defaults(), progress -> holder[0].cancel());

        assertThatThrownBy(() -> holder[0].result().get(60, TimeUnit.SECONDS)).isInstanceOfAny(
                CancellationException.class, ExecutionException.class);
        assertThat(holder[0].result()).isCompletedExceptionally();
        assertThat(holder[0].isCancelled()).isTrue();
        assertThat(sessions.getAllSessions()).isEmpty();
        assertThat(service.shares()).isEmpty();
        try (Stream<Path> walk = Files.walk(stateDir)) {
            assertThat(walk.filter(p -> !p.equals(stateDir)).toList()).as("residue in the state directory").isEmpty();
        }
        assertThat(Files.readAllBytes(file)).hasSize(20 * 1024 * 1024);
    }

    @Test
    void changingAFileStopsTheShareAndNeverServesMismatchedData() throws Exception {
        Path file = tempDir.resolve("clip.bin");
        fillRandom(file, 4L * 1024 * 1024, 9);
        Share share = share(file);
        TorrentSession session = sessions.getSession(share.infoHash());
        await().atMost(Duration.ofSeconds(30)).until(() -> session.isComplete() && session.isRunning());

        service.checkNow();
        assertThat(share.status()).as("unchanged").isEqualTo(ShareStatus.SHARING);
        assertThat(session.isRunning()).isTrue();

        Files.write(file, new byte[] {1, 2, 3}, java.nio.file.StandardOpenOption.APPEND);
        periodic.fire();

        assertThat(share.status()).isEqualTo(ShareStatus.CONTENT_CHANGED);
        assertThat(session.isRunning()).isFalse();
        sessions.applyQueueLimits();
        assertThat(session.isRunning()).as("the queue must not start it again").isFalse();
        assertThat(new ShareStore(stateDir).load()).singleElement().extracting(ShareStore.Entry::status)
                .isEqualTo(ShareStatus.CONTENT_CHANGED);
    }

    @Test
    void aChangeOfModificationTimeAloneIsAChange() throws Exception {
        Path file = tempDir.resolve("same-size.bin");
        fillRandom(file, 2L * 1024 * 1024, 10);
        Share share = share(file);

        Files.setLastModifiedTime(file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 5000));
        service.checkNow();

        assertThat(share.status()).isEqualTo(ShareStatus.CONTENT_CHANGED);
    }

    @Test
    void aDeletedFileIsAChange() throws Exception {
        Path file = tempDir.resolve("gone.bin");
        fillRandom(file, 1024 * 1024, 11);
        Share share = share(file);

        Files.delete(file);
        service.checkNow();

        assertThat(share.status()).isEqualTo(ShareStatus.CONTENT_CHANGED);
    }

    @Test
    void theCheckRunsPeriodically() {
        assertThat(periodic.scheduledCount()).isEqualTo(1);
        assertThat(periodic.lastPeriodMillis()).isBetween(10_000L, 300_000L);
    }

    @Test
    void thingsThatCannotBeSharedAreRefusedWithAClearReason() throws Exception {
        Path empty = Files.write(tempDir.resolve("empty.bin"), new byte[0]);
        Path emptyFolder = Files.createDirectories(tempDir.resolve("nothing"));

        assertThatThrownBy(() -> share(tempDir.resolve("missing"))).hasMessageContaining("does not exist");
        assertThatThrownBy(() -> share(empty)).hasMessageContaining("no data");
        assertThatThrownBy(() -> share(emptyFolder)).hasMessageContaining("no data");
        assertThat(sessions.getAllSessions()).isEmpty();
    }

    @Test
    void sharingTheSameContentTwiceIsRefused() throws Exception {
        Path file = tempDir.resolve("once.bin");
        fillRandom(file, 1024 * 1024, 12);
        share(file);

        assertThatThrownBy(() -> share(file)).hasMessageContaining("already");
        assertThat(sessions.getAllSessions()).hasSize(1);
    }

    @Test
    void theEstimateIsTheElapsedTimeScaledByWhatIsLeft() {
        assertThat(Progress.at(250, 1000, Duration.ofSeconds(10))).isEqualTo(new Progress(250, 1000, 30_000));
        assertThat(Progress.at(1000, 1000, Duration.ofSeconds(40))).isEqualTo(new Progress(1000, 1000, 0));
        assertThat(Progress.at(0, 1000, Duration.ofSeconds(5)).etaMillis()).isEqualTo(-1);
    }

    @Test
    void theLinksOfAShareCarryTheNodeTheRelaysAndAnotherClientCanReadTheMagnet() throws Exception {
        Path file = tempDir.resolve("clip.bin");
        fillRandom(file, 1024 * 1024, 20);
        Share share = share(file);
        com.example.jtorrent.identity.NodeIdentity identity = new com.example.jtorrent.identity.IdentityStore(
                Files.createDirectories(tempDir.resolve("id"))).loadOrCreate();

        ShareService.Links links = service.linksFor(share, identity, List.of(java.net.URI.create("https://relay.example.com")),
                List.of("203.0.113.5:6881"));

        assertThat(links.peerNexus()).startsWith("peernexus://s/");
        assertThat(ShareLink.parse(links.peerNexus()).nodeId()).isEqualTo(identity.nodeId());
        assertThat(links.https()).startsWith("https://relay.example.com/s/");
        assertThat(ShareLink.parse(links.https()).infoHashHex()).isEqualTo(share.infoHash());
        assertThat(links.magnet()).startsWith("magnet:?xt=urn:btih:" + share.infoHash()).contains("x.pe=");
        assertThat(service.linksFor(share, identity, List.of(), List.of()).https()).as("no relay, no web link")
                .isNull();
        assertThat(service.qrPng(links.peerNexus())).hasSizeGreaterThan(100);
    }

    @Test
    void aPrivateShareHasLinksButNoMagnetBecauseOtherClientsCannotReadIt() throws Exception {
        Path file = tempDir.resolve("secret.bin");
        fillRandom(file, 256 * 1024, 22);
        Share share = service.createShare(file, ShareOptions.encrypted(), null).result().get(60, TimeUnit.SECONDS);
        com.example.jtorrent.identity.NodeIdentity identity = new com.example.jtorrent.identity.IdentityStore(
                Files.createDirectories(tempDir.resolve("id2"))).loadOrCreate();

        ShareService.Links links = service.linksFor(share, identity, List.of(), List.of("203.0.113.5:6881"));

        assertThat(links.peerNexus()).startsWith("peernexus://s/");
        assertThat(links.magnet()).isNull();
    }

    @Test
    void theTorrentCanBeExportedButNeverOverwritesAFile() throws Exception {
        Path file = tempDir.resolve("clip.bin");
        fillRandom(file, 1024 * 1024, 21);
        Share share = share(file);
        Path target = tempDir.resolve("export").resolve("clip.torrent");

        Files.createDirectories(target.getParent());
        service.exportTorrent(share, target);

        assertThat(TorrentFile.parse(target.toFile()).infoHashHex()).isEqualTo(share.infoHash());
        assertThatThrownBy(() -> service.exportTorrent(share, target)).hasMessageContaining("exists");
    }

    @Test
    void aSharedTorrentNeverAnnouncesToPublicTrackers() throws Exception {
        Path file = tempDir.resolve("quiet.bin");
        fillRandom(file, 1024 * 1024, 30);

        Share share = share(file);

        TorrentSession session = sessions.getSession(share.infoHash());
        await().atMost(Duration.ofSeconds(30)).until(() -> session.getTorrentFile() != null);
        assertThat(session.getTrackerStatuses())
                .as("a share has no tracker: peers come from the link, the DHT and the relay").isEmpty();
    }
}
