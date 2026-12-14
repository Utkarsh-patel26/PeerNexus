package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.share.PrivateShareFiles;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.share.ShareService;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A private share end to end: encrypted at the sender, decrypted at the recipient who holds the whole link. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PrivateShareIntegrationTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager senderSessions;
    private TorrentSessionManager receiverSessions;
    private Config senderConfig;
    private ShareService shares;
    private ExecutorService executor;
    private NodeIdentity identity;
    private Path folder;
    private Path logFile;

    private Config config(String name, String address) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress(address);
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        return config;
    }

    @BeforeEach
    void setUp() throws Exception {
        logFile = tempDir.resolve("test.log");
        Logger.setLogFile(logFile);
        Logger.setGlobalLevel("DEBUG");
        senderConfig = config("sender", "127.0.0.2");
        senderSessions = new TorrentSessionManager(senderConfig);
        receiverSessions = new TorrentSessionManager(config("receiver", "127.0.0.3"));
        executor = Executors.newSingleThreadExecutor();
        shares = new ShareService(senderSessions, senderConfig, new ManualPeriodic(), Clock.systemUTC(), executor);
        identity = new IdentityStore(Path.of(senderConfig.getStateDirectory())).loadOrCreate();
        folder = Files.createDirectories(tempDir.resolve("holiday photos"));
        Files.createDirectories(folder.resolve("day 1"));
        byte[] big = new byte[1_500_000];
        new Random(5).nextBytes(big);
        Files.write(folder.resolve("day 1").resolve("caf\u00e9.bin"), big);
        Files.write(folder.resolve("empty.txt"), new byte[0]);
        Files.writeString(folder.resolve("notes.txt"), "PLAINTEXT-MARKER ".repeat(2000), StandardCharsets.UTF_8);
    }

    @AfterEach
    void tearDown() {
        senderSessions.shutdown();
        receiverSessions.shutdown();
        executor.shutdownNow();
        Logger.setLogFile(null);
    }

    private Share sharePrivately() throws Exception {
        return shares.createShare(folder, ShareOptions.encrypted(), null).result().get(60, TimeUnit.SECONDS);
    }

    private String linkTo(Share share) {
        return ShareLink.forShare(share, identity, List.of(), List.of("127.0.0.2:" + senderConfig.getPort()))
                .toPeerNexusUri();
    }

    private static List<Path> files(Path directory) throws Exception {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile).toList();
        }
    }

    @Test
    void theRecipientHoldingTheWholeLinkGetsTheFolderBackIntactAndNoEncryptedCopyIsLeft() throws Exception {
        Share share = sharePrivately();
        String link = linkTo(share);
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiverSessions).receive(link, out);

        await().atMost(Duration.ofSeconds(240)).until(() -> ShareReceiver.outcome(hash).isPresent());
        ShareReceiver.Outcome outcome = ShareReceiver.outcome(hash).get();
        assertThat(outcome.error()).isNull();
        assertThat(outcome.path()).isEqualTo(out.resolve("holiday photos"));
        for (Path source : files(folder)) {
            Path copy = outcome.path().resolve(folder.relativize(source));
            assertThat(Files.mismatch(source, copy)).as(folder.relativize(source).toString()).isEqualTo(-1L);
        }
        try (Stream<Path> top = Files.list(out)) {
            assertThat(top.map(p -> p.getFileName().toString())).as("the encrypted copy was removed")
                    .containsExactly("holiday photos");
        }
        assertThat(link).contains("&k=");
        assertThat(share.isPrivate()).isTrue();
    }

    @Test
    void whatTheSenderKeepsAndSendsHoldsNoPlaintextAndNoOriginalNames() throws Exception {
        Share share = sharePrivately();

        assertThat(share.cache()).isNotNull();
        assertThat(share.totalBytes()).as("the link says how big the content is, not the ciphertext").isEqualTo(
                1_500_000L + 17 * 2000);
        for (Path file : files(share.cache())) {
            String bytes = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            assertThat(bytes).doesNotContain("PLAINTEXT-MARKER").doesNotContain("notes").doesNotContain("holiday");
        }
        String torrent = new String(Files.readAllBytes(share.torrentFile()), StandardCharsets.ISO_8859_1);
        assertThat(torrent).as("the torrent names nothing of the content").doesNotContain("holiday")
                .doesNotContain("notes.txt").doesNotContain("café");
        assertThat(senderSessions.getSession(share.infoHash()).getTorrentFile().isPrivate()).isTrue();
        assertThat(senderSessions.getSession(share.infoHash()).isPrivateShare()).isTrue();
    }

    @Test
    void aLinkWithAWrongKeyDownloadsButGivesAClearErrorAndNoContent() throws Exception {
        Share share = sharePrivately();
        ShareLink real = ShareLink.parse(linkTo(share));
        String wrong = ShareLink.of(real.infoHash(), real.nodeId(), real.relays(), real.addresses(), real.name(),
                real.size(), PrivateShareFiles.newKey()).toPeerNexusUri();
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiverSessions).receive(wrong, out);

        await().atMost(Duration.ofSeconds(240)).until(() -> ShareReceiver.outcome(hash).isPresent());
        assertThat(ShareReceiver.outcome(hash).get().error()).contains("key is wrong");
        assertThat(ShareReceiver.outcome(hash).get().path()).isNull();
        for (Path file : files(out)) {
            String bytes = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            assertThat(bytes).as("only ciphertext is on disk: %s", file).doesNotContain("PLAINTEXT-MARKER");
        }
        assertThat(out.resolve("holiday photos")).doesNotExist();
    }

    @Test
    void aLinkWithoutTheKeySaysTheShareIsPrivateInsteadOfLeavingUnreadableFiles() throws Exception {
        Share share = sharePrivately();
        ShareLink real = ShareLink.parse(linkTo(share));
        String keyless = ShareLink.of(real.infoHash(), real.nodeId(), real.relays(), real.addresses(), real.name(),
                real.size(), null).toPeerNexusUri();
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiverSessions).receive(keyless, out);

        await().atMost(Duration.ofSeconds(240)).until(() -> ShareReceiver.outcome(hash).isPresent());
        assertThat(ShareReceiver.outcome(hash).get().error()).contains("private").contains("missing its key");
    }

    @Test
    void aPieceThatWentBadOnTheRecipientsDiskAfterItWasCheckedIsDownloadedAgainAndTheShareStillOpens()
            throws Exception {
        Share share = sharePrivately();
        ShareLink real = ShareLink.parse(linkTo(share));
        String keyless = ShareLink.of(real.infoHash(), real.nodeId(), real.relays(), real.addresses(), real.name(),
                real.size(), null).toPeerNexusUri();
        Path out = Files.createDirectories(tempDir.resolve("downloads"));
        String hash = new ShareReceiver(receiverSessions).receive(keyless, out);
        await().atMost(Duration.ofSeconds(240)).until(() -> ShareReceiver.outcome(hash).isPresent());
        Config receiverConfig = receiverSessions.getConfig();
        receiverSessions.shutdown(); // every piece is recorded as complete; the encrypted files stay
        Path biggest;
        try (Stream<Path> walk = Files.walk(out)) {
            biggest = walk.filter(Files::isRegularFile).max(java.util.Comparator.comparingLong(p -> p.toFile().length()))
                    .orElseThrow();
        }
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(biggest.toFile(), "rw")) {
            file.seek(700_000);
            int b = file.read();
            file.seek(700_000);
            file.write(b ^ 0xff); // a bad sector, a bit flip: the state file still says the piece is fine
        }
        receiverSessions = new TorrentSessionManager(receiverConfig);

        String again = new ShareReceiver(receiverSessions).receive(linkTo(share), out);

        await().atMost(Duration.ofSeconds(240)).until(() -> ShareReceiver.outcome(again).isPresent());
        ShareReceiver.Outcome outcome = ShareReceiver.outcome(again).get();
        assertThat(outcome.error()).as("the bad piece was fetched again").isNull();
        for (Path source : files(folder)) {
            Path copy = outcome.path().resolve(folder.relativize(source));
            assertThat(Files.mismatch(source, copy)).as(folder.relativize(source).toString()).isEqualTo(-1L);
        }
    }

    @Test
    void theKeyIsInNoLogLineAndNothingIsToldToTheDhtOrToTrackers() throws Exception {
        senderConfig.setPexEnabled(true);
        Config receiverConfig = config("receiver2", "127.0.0.4");
        receiverConfig.setDhtEnabled(true);
        receiverConfig.setDhtBootstrapNodes(List.of());
        TorrentSessionManager dhtReceiver = new TorrentSessionManager(receiverConfig);
        try {
            Share share = sharePrivately();
            String link = linkTo(share);
            byte[] key = ShareLink.parse(link).contentKey();
            Path out = Files.createDirectories(tempDir.resolve("downloads"));

            String hash = new ShareReceiver(dhtReceiver).receive(link, out);

            await().atMost(Duration.ofSeconds(240)).until(() -> ShareReceiver.outcome(hash).isPresent());
            assertThat(ShareReceiver.outcome(hash).get().error()).isNull();
            String log = Files.readString(logFile, StandardCharsets.UTF_8);
            assertThat(log).isNotEmpty();
            assertThat(log).doesNotContain(HexFormat.of().formatHex(key))
                    .doesNotContain(Base64.getEncoder().encodeToString(key))
                    .doesNotContain(Base64.getUrlEncoder().withoutPadding().encodeToString(key))
                    .doesNotContain(link.substring(link.indexOf("&k=") + 3).split("&")[0]);
            assertThat(log).as("the receiver of a private share never starts the DHT for it")
                    .doesNotContain("Starting DHT for peer discovery").doesNotContain("Querying DHT")
                    .doesNotContain("in the DHT").doesNotContain("fallback public trackers");
        } finally {
            dhtReceiver.shutdown();
        }
    }

    @Test
    void theReceivingSessionIsPrivateFromTheFirstMomentBeforeAnyMetadataIsKnown() throws Exception {
        Share share = sharePrivately();
        Path out = Files.createDirectories(tempDir.resolve("downloads"));

        String hash = new ShareReceiver(receiverSessions).add(linkTo(share), out);

        TorrentSession session = receiverSessions.getSession(hash);
        assertThat(session.isPrivateShare()).isTrue();
        assertThat(session.getTorrentFile()).as("no metadata yet").isNull();
        assertThat(URI.create(linkTo(share)).getScheme()).isEqualTo("peernexus");
    }
}
