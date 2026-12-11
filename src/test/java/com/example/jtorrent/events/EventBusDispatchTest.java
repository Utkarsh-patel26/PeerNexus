package com.example.jtorrent.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.persistence.DownloadState.DownloadStatus;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** A subscriber to a kind of event gets every event of that kind, subclasses included. */
class EventBusDispatchTest {

    @Test
    void aSubscriberToTorrentEventReceivesEverySpecificEventAndOneToTheSpecificClassOnlyItsOwn() {
        EventBus bus = EventBus.getInstance();
        List<TorrentEvent> everything = new CopyOnWriteArrayList<>();
        List<TorrentStateChangedEvent> states = new CopyOnWriteArrayList<>();
        Consumer<TorrentEvent> all = everything::add;
        Consumer<TorrentStateChangedEvent> only = states::add;
        bus.subscribe(TorrentEvent.class, all);
        bus.subscribe(TorrentStateChangedEvent.class, only);
        try {
            byte[] hash = new byte[20];
            bus.publish(new TorrentStateChangedEvent(hash, DownloadStatus.DOWNLOADING, DownloadStatus.COMPLETED));
            bus.publish(new PieceCompletedEvent(hash, 3, 16384, true));
            bus.publish(new DhtStatsEvent(4, 2, 9));

            assertThat(everything).extracting(e -> e.getClass().getSimpleName())
                    .containsExactly("TorrentStateChangedEvent", "PieceCompletedEvent", "DhtStatsEvent");
            assertThat(states).hasSize(1);
        } finally {
            bus.unsubscribe(TorrentEvent.class, all);
            bus.unsubscribe(TorrentStateChangedEvent.class, only);
        }
    }

    @Test
    void aSubscriberIsNotCalledTwiceForOneEvent() {
        EventBus bus = EventBus.getInstance();
        List<TorrentEvent> seen = new CopyOnWriteArrayList<>();
        Consumer<TorrentEvent> all = seen::add;
        bus.subscribe(TorrentEvent.class, all);
        try {
            bus.publish(new DhtStatsEvent(1, 1, 1));

            assertThat(seen).hasSize(1);
        } finally {
            bus.unsubscribe(TorrentEvent.class, all);
        }
    }
}
