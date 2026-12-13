package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A received share carries on after a restart, after the sender went away, and after the connection was lost. */
class ShareResumeIntegrationTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 48;

    @TempDir
    Path tempDir;

    private TorrentFixture fixture;
    private String link;

    private Path config() throws Exception {
        Path file = tempDir.resolve("config.json");
        Files.writeString(file, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}",
                StandardCharsets.UTF_8);
        return file;
    }

    private FakeSeeder seeder(FakeHttpTracker tracker) throws Exception {
        fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES, PIECE,
                tracker.announceUrl());
        FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                .withMetadata(fixture.torrent.infoBytes());
        link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                List.of("127.0.0.1:" + seeder.address().getPort()), "payload.bin", fixture.content.length, null)
                .toPeerNexusUri();
        return seeder;
    }

    /** Add the link and confirm the choice of files (everything). */
    private TorrentSession receive(AppServices services, Path out) throws Exception {
        TorrentSession session = services.addDownload(link, out.toString());
        await().atMost(Duration.ofSeconds(60)).until(session::isAwaitingFileSelection);
        session.confirmFileSelection();
        return session;
    }

    @Test
    @Timeout(240)
    void aSenderThatGoesOfflineAndComesBackIsPickedUpAgainAndNothingVerifiedIsFetchedTwice() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            FakeSeeder seeder = seeder(tracker).servingOnlyFirst(20);
            AppServices services = AppServices.open(config());
            try {
                Path out = tempDir.resolve("out");
                TorrentSession session = receive(services, out);
                await().atMost(Duration.ofSeconds(120)).until(() -> session.getDownloadState() != null
                        && session.getDownloadState().getCompletedPieceCount() >= 20);

                seeder.goOffline();
                int requestsBefore = seeder.requestedPieces().size();
                seeder.comeBack(PIECES);

                await().atMost(Duration.ofSeconds(150)).until(session::isComplete);
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                List<Integer> afterwards = seeder.requestedPieces().subList(requestsBefore,
                        seeder.requestedPieces().size());
                assertThat(afterwards).as("pieces asked for after the sender came back")
                        .allMatch(piece -> piece >= 20);
            } finally {
                services.shutdown();
                seeder.close();
            }
        }
    }

    @Test
    @Timeout(240)
    void aRestartCarriesOnFromTheVerifiedPiecesWithoutAskingAgain() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            FakeSeeder seeder = seeder(tracker).servingOnlyFirst(20);
            Path out = tempDir.resolve("out");
            Path config = config();
            BitSet verified;
            AppServices first = AppServices.open(config);
            try {
                TorrentSession session = receive(first, out);
                await().atMost(Duration.ofSeconds(120)).until(() -> session.getDownloadState() != null
                        && session.getDownloadState().getCompletedPieceCount() >= 20);
                verified = (BitSet) session.getDownloadState().getCompletedPieces().clone();
            } finally {
                first.shutdown();
            }
            int requestsBefore = seeder.requestedPieces().size();
            seeder.goOffline();
            seeder.comeBack(PIECES);

            AppServices second = AppServices.open(config);
            try {
                String hash = fixture.torrent.infoHashHex();
                await().atMost(Duration.ofSeconds(30)).until(() -> second.sessions().getSession(hash) != null);
                TorrentSession session = second.sessions().getSession(hash);

                await().atMost(Duration.ofSeconds(150)).until(session::isComplete);
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                List<Integer> afterwards = seeder.requestedPieces().subList(requestsBefore,
                        seeder.requestedPieces().size());
                assertThat(afterwards).as("no piece that was verified before the restart is asked for again")
                        .noneMatch(verified::get);
            } finally {
                second.shutdown();
                seeder.close();
            }
        }
    }

    @Test
    @Timeout(240)
    void aConnectionLostMidTransferIsReopenedAndTheTransferCompletes() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            FakeSeeder seeder = seeder(tracker).servingOnlyFirst(PIECES);
            AppServices services = AppServices.open(config());
            try {
                Path out = tempDir.resolve("out");
                TorrentSession session = receive(services, out);
                await().atMost(Duration.ofSeconds(120)).until(() -> session.getDownloadState() != null
                        && session.getDownloadState().getCompletedPieceCount() >= 5);

                // the network changed under the connection: it is gone without either side closing it politely
                seeder.goOffline();
                seeder.comeBack(PIECES);

                await().atMost(Duration.ofSeconds(150)).until(session::isComplete);
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
            } finally {
                services.shutdown();
                seeder.close();
            }
        }
    }

    @Test
    @Timeout(240)
    void aSenderThatIsNotThereWhenTheLinkIsOpenedIsRetriedUntilItAnswers() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            FakeSeeder seeder = seeder(tracker).servingOnlyFirst(PIECES);
            seeder.goOffline();
            AppServices services = AppServices.open(config());
            try {
                Path out = tempDir.resolve("out");
                TorrentSession session = services.addDownload(link, out.toString());
                services.sessions().startTorrent(fixture.torrent.infoHashHex());
                // the first attempts fail: nobody answers
                await().pollDelay(Duration.ofSeconds(6)).atMost(Duration.ofSeconds(30)).until(() -> true);
                assertThat(session.isComplete()).isFalse();

                seeder.comeBack(PIECES);
                await().atMost(Duration.ofSeconds(60)).until(session::isAwaitingFileSelection);
                session.confirmFileSelection();

                await().atMost(Duration.ofSeconds(150)).until(session::isComplete);
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
            } finally {
                services.shutdown();
                seeder.close();
            }
        }
    }
}
