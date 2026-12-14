package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.core.PeriodicRunner;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class NetworkWatcherTest {

    private final AtomicReference<Set<String>> addresses = new AtomicReference<>(Set.of("192.168.1.20"));
    private final AtomicReference<Runnable> tick = new AtomicReference<>();
    private final AtomicInteger cancelled = new AtomicInteger();
    private final AtomicInteger changes = new AtomicInteger();

    private NetworkWatcher watcher() {
        PeriodicRunner runner = (period, task) -> {
            tick.set(task);
            return cancelled::incrementAndGet;
        };
        NetworkWatcher watcher = new NetworkWatcher(addresses::get, runner, 5000, changes::incrementAndGet);
        watcher.start();
        return watcher;
    }

    @Test
    void nothingIsReportedWhileTheAddressesStayTheSame() {
        watcher();

        tick.get().run();
        tick.get().run();

        assertThat(changes).hasValue(0);
    }

    @Test
    void aNewAddressIsReportedOnceAndNotAgainUntilTheNextChange() {
        watcher();

        addresses.set(Set.of("192.168.1.20", "10.8.0.2"));
        tick.get().run();
        tick.get().run();

        assertThat(changes).hasValue(1);

        addresses.set(Set.of("10.8.0.2"));
        tick.get().run();

        assertThat(changes).hasValue(2);
    }

    @Test
    void theOrderOfTheAddressesIsNotAChange() {
        Set<String> first = new java.util.LinkedHashSet<>(java.util.List.of("a", "b"));
        Set<String> second = new java.util.LinkedHashSet<>(java.util.List.of("b", "a"));
        addresses.set(first);
        watcher();

        addresses.set(second);
        tick.get().run();

        assertThat(changes).hasValue(0);
    }

    @Test
    void aFailureToListTheAddressesIsNotTakenForAChange() {
        NetworkWatcher watcher = new NetworkWatcher(() -> {
            throw new IllegalStateException("the interface list could not be read");
        }, (period, task) -> {
            tick.set(task);
            return cancelled::incrementAndGet;
        }, 5000, changes::incrementAndGet);
        watcher.start();

        tick.get().run();

        assertThat(changes).hasValue(0);
    }

    @Test
    void closingStopsTheChecks() {
        NetworkWatcher watcher = watcher();

        watcher.close();

        assertThat(cancelled).hasValue(1);
    }

    @Test
    void theSystemListLeavesOutLoopbackAndNeverFails() {
        Set<String> found = new HashSet<>(NetworkWatcher.systemAddresses());

        assertThat(found).doesNotContain("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");
        assertThat(found).allSatisfy(address -> assertThat(address).isNotBlank());
    }
}
