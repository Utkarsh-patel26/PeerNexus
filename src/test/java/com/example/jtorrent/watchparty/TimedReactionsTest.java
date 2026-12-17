package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.watchparty.TimedReactions.Reaction;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Reactions kept per video, in the order of the video, within limits. */
class TimedReactionsTest {

    private static Reaction at(long position) {
        return new Reaction(position, "x", new byte[] {1});
    }

    @Test
    void reactionsComeBackInTheOrderOfTheVideoNotTheOrderTheyWereMade() {
        TimedReactions kept = new TimedReactions();
        kept.add("a#0", at(9_000));
        kept.add("a#0", at(1_000));
        kept.add("a#0", at(5_000));

        assertThat(kept.of("a#0")).extracting(Reaction::positionMillis).containsExactly(1_000L, 5_000L, 9_000L);
    }

    @Test
    void anotherVideoHasItsOwnReactionsAndAnUnknownOneHasNone() {
        TimedReactions kept = new TimedReactions();
        kept.add("a#0", at(1));
        kept.add("b#0", at(2));
        kept.add("b#1", at(3));

        assertThat(kept.of("a#0")).hasSize(1);
        assertThat(kept.of("b#0")).extracting(Reaction::positionMillis).containsExactly(2L);
        assertThat(kept.of("nothing#0")).isEmpty();
    }

    @Test
    void aVideoKeepsTheNewestOnesAndTheOldestVideoGoesWhenThereAreTooMany() {
        TimedReactions kept = new TimedReactions();
        for (int i = 0; i < TimedReactions.MAX_PER_VIDEO + 10; i++) {
            kept.add("busy#0", at(i));
        }
        assertThat(kept.of("busy#0")).hasSize(TimedReactions.MAX_PER_VIDEO);
        assertThat(kept.of("busy#0").get(0).positionMillis()).isEqualTo(10);

        for (int v = 0; v < TimedReactions.MAX_VIDEOS + 1; v++) {
            kept.add("v" + v + "#0", at(1));
        }
        assertThat(kept.of("busy#0")).isEmpty();
        assertThat(kept.of("v" + TimedReactions.MAX_VIDEOS + "#0")).hasSize(1);
    }

    @Test
    void clearForgetsEverything() {
        TimedReactions kept = new TimedReactions();
        kept.add("a#0", at(1));
        kept.clear();

        assertThat(kept.of("a#0")).isEqualTo(List.of());
    }
}
