package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.PeerConnectedEvent;
import com.example.jtorrent.events.PeerDisconnectedEvent;
import com.example.jtorrent.events.PieceCompletedEvent;
import com.example.jtorrent.events.TorrentEvent;
import com.example.jtorrent.events.TorrentStateChangedEvent;
import com.example.jtorrent.events.TrackerResponseEvent;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState.DownloadStatus;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The event bus carries what happens in a real transfer: state, peers, tracker answers and pieces. */
class EventsDuringTransferTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 4;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void aLoopbackDownloadPublishesStateTrackerPeerAndPieceEventsToARecordingSubscriber() throws Exception {
        List<TorrentEvent> recorded = new CopyOnWriteArrayList<>();
        Consumer<TorrentEvent> recorder = recorded::add;
        EventBus.getInstance().subscribe(TorrentEvent.class, recorder);
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            byte[] hash = fixture.torrent.infoHash();
            try (FakeSeeder seeder = new FakeSeeder(hash, fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(true);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("events"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // outcome asserted through events
                    }
                }, "events-runner");
                runner.setDaemon(true);
                runner.start();

                await().atMost(Duration.ofSeconds(60)).until(() -> ofType(recorded, hash,
                        TorrentStateChangedEvent.class).stream().anyMatch(e -> e.getNewStatus() == DownloadStatus.SEEDING));
                session.stop();
                runner.join(30_000);
                await().atMost(Duration.ofSeconds(30)).until(() -> !ofType(recorded, hash,
                        PeerDisconnectedEvent.class).isEmpty() && ofType(recorded, hash, PieceCompletedEvent.class)
                                .size() >= PIECES);

                List<TorrentStateChangedEvent> states = ofType(recorded, hash, TorrentStateChangedEvent.class);
                assertThat(states).extracting(TorrentStateChangedEvent::getNewStatus)
                        .containsSubsequence(DownloadStatus.COMPLETED, DownloadStatus.SEEDING);
                assertThat(states.get(0).getOldStatus()).isNotEqualTo(states.get(0).getNewStatus());

                List<TrackerResponseEvent> answers = ofType(recorded, hash, TrackerResponseEvent.class);
                assertThat(answers).isNotEmpty();
                assertThat(answers.get(0).getTrackerUrl()).isEqualTo(tracker.announceUrl());
                assertThat(answers.get(0).isSuccess()).isTrue();
                assertThat(answers.get(0).getPeerCount()).isEqualTo(1);

                List<PeerConnectedEvent> connected = ofType(recorded, hash, PeerConnectedEvent.class);
                assertThat(connected).hasSize(1);
                assertThat(connected.get(0).getPeerAddress()).isEqualTo(seeder.address());
                List<PeerDisconnectedEvent> gone = ofType(recorded, hash, PeerDisconnectedEvent.class);
                assertThat(gone.get(0).getPeerAddress()).isEqualTo(seeder.address());
                assertThat(gone.get(0).getReason()).isNotBlank();

                List<PieceCompletedEvent> pieces = ofType(recorded, hash, PieceCompletedEvent.class);
                assertThat(pieces).extracting(PieceCompletedEvent::getPieceIndex).containsExactlyInAnyOrder(0, 1, 2, 3);
                assertThat(pieces).allMatch(PieceCompletedEvent::isHashValid);
            }
        } finally {
            EventBus.getInstance().unsubscribe(TorrentEvent.class, recorder);
        }
    }

    private static <T extends TorrentEvent> List<T> ofType(List<TorrentEvent> events, byte[] hash, Class<T> type) {
        return events.stream().filter(type::isInstance).map(type::cast)
                .filter(e -> Arrays.equals(e.getInfoHash(), hash)).toList();
    }
}
