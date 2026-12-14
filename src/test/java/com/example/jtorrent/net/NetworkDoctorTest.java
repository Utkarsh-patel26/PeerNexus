package com.example.jtorrent.net;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.relay.RelayEndpoint;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class NetworkDoctorTest {

    private static final RelayEndpoint FIRST = RelayEndpoint.parse("tcp://first.example.org:7700");
    private static final RelayEndpoint SECOND = RelayEndpoint.parse("tcp://second.example.org:7700");

    private record Fake(long firstMillis, long secondMillis, List<RelayEndpoint> asked) implements NetworkDoctor.Probes {
        @Override
        public List<InetAddress> localAddresses() {
            return List.of();
        }

        @Override
        public int localPort() {
            return 6881;
        }

        @Override
        public List<NetworkClassifier.Observation> observe(List<RelayEndpoint> relays) {
            asked.addAll(relays);
            return List.of();
        }

        @Override
        public Optional<String> portMappingMethod() {
            return Optional.empty();
        }

        @Override
        public Optional<InetAddress> routerExternal() {
            return Optional.empty();
        }

        @Override
        public long latencyMillis(RelayEndpoint relay) {
            return relay.equals(FIRST) ? firstMillis : secondMillis;
        }
    }

    @Test
    void theFirstReachableRelayIsTheHomeRelayAndItsLatencyIsReported() {
        NetworkReport report = NetworkDoctor.run(List.of(FIRST, SECOND), new Fake(-1, 41, new java.util.ArrayList<>()));

        assertThat(report.relay().endpoint()).isEqualTo(SECOND.url());
        assertThat(report.relay().reachable()).isTrue();
        assertThat(report.relay().latencyMillis()).isEqualTo(41);
    }

    @Test
    void whenTheFirstRelayAnswersItStaysTheHomeRelayEvenIfAnotherIsFaster() {
        NetworkReport report = NetworkDoctor.run(List.of(FIRST, SECOND), new Fake(90, 5, new java.util.ArrayList<>()));

        assertThat(report.relay().endpoint()).isEqualTo(FIRST.url());
        assertThat(report.relay().latencyMillis()).isEqualTo(90);
    }

    @Test
    void noRelayAnsweringIsReportedAsNotReachableWithAdvice() {
        NetworkReport report = NetworkDoctor.run(List.of(FIRST), new Fake(-1, -1, new java.util.ArrayList<>()));

        assertThat(report.relay().reachable()).isFalse();
        assertThat(report.advice()).anyMatch(line -> line.contains("did not answer"));
    }

    @Test
    void onlyTheFirstThreeRelaysAreAsked() {
        List<RelayEndpoint> many = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            many.add(RelayEndpoint.parse("tcp://r" + i + ".example.org:7700"));
        }
        List<RelayEndpoint> asked = new java.util.ArrayList<>();

        NetworkDoctor.run(many, new Fake(1, 1, asked));

        assertThat(asked).containsExactlyElementsOf(many.subList(0, 3));
    }
}
