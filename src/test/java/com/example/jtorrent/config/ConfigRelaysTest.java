package com.example.jtorrent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class ConfigRelaysTest {

    @Test
    void noRelayIsBuiltInSoNothingIsSentToAServerTheUserDidNotChoose() {
        assertThat(new Config().getRelays()).isEmpty();
    }

    @Test
    void relaysSurviveAJsonRoundTrip() {
        Config config = new Config();
        config.setRelays(List.of("https://relay.example.org", "tcp://10.0.0.5:7700"));

        Config again = Config.fromJson(config.toJson());

        assertThat(again.getRelays()).containsExactly("https://relay.example.org", "tcp://10.0.0.5:7700");
    }

    @Test
    void aCopyDoesNotShareTheListWithTheOriginal() {
        Config config = new Config();
        config.setRelays(List.of("https://relay.example.org"));
        Config copy = config.copy();

        config.setRelays(List.of());

        assertThat(copy.getRelays()).containsExactly("https://relay.example.org");
    }

    @Test
    void aRelayAddressThatCannotBeUsedIsRefusedWithTheNameOfTheSetting() {
        assertThatThrownBy(() -> Config.fromJson("{\"relays\": [\"relay.example.org:7700\"]}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("relays");
    }

    @Test
    void moreRelaysThanALinkCanCarryAreStillAllowedInTheSettings() {
        Config config = Config.fromJson("{\"relays\": [\"https://a.example\", \"https://b.example\", "
                + "\"https://c.example\", \"https://d.example\", \"https://e.example\"]}");

        assertThat(config.getRelays()).hasSize(5);
    }
}
