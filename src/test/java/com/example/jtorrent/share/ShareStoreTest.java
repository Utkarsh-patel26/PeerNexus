package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShareStoreTest {

    @Test
    void independentWritersKeepUnrelatedAddsEditsAndRemovals(@TempDir Path dir) throws Exception {
        var first = new ShareStore(dir);
        var second = new ShareStore(dir);
        var a = entry("a");
        var b = entry("b");
        var c = entry("c");
        first.commit(List.of(), List.of(a));
        var stale = second.load();
        first.commit(List.of(a), List.of(a, b));
        second.commit(stale, List.of(a, c));
        assertThat(first.load()).containsExactly(a, b, c);
        first.commit(List.of(a, b), List.of(b));
        second.commit(List.of(a, c), List.of(a));
        assertThat(second.load()).containsExactly(b);
    }

    @Test
    void conflictingRemovalDoesNotOverwriteAnUpdatedShare(@TempDir Path dir) throws Exception {
        var writer = new ShareStore(dir);
        var other = new ShareStore(dir);
        var old = entry("a");
        var paused = new ShareStore.Entry("a", "a", "a.torrent", 100, ShareStatus.PAUSED,
                ShareTerms.NONE, 0, "fixture", "cache/a");
        writer.commit(List.of(), List.of(old));
        writer.commit(List.of(old), List.of(paused));
        assertThatThrownBy(() -> other.commit(List.of(old), List.of()))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("Another writer");
        assertThat(other.load()).containsExactly(paused);
    }

    @Test
    void twoServicesCanPublishSimultaneously(@TempDir Path dir) throws Exception {
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var writes = new java.util.ArrayList<java.util.concurrent.Future<Void>>();
            for (String name : List.of("one", "two")) {
                writes.add(workers.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    new ShareStore(dir).commit(List.of(), List.of(entry(name)));
                    return null;
                }));
            }
            for (var write : writes) {
                write.get(15, TimeUnit.SECONDS);
            }
        }
        assertThat(new ShareStore(dir).load()).containsExactlyInAnyOrder(entry("one"), entry("two"));
    }

    @Test
    void unreadableListIsBackedUpOnceBeforeReplacement(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("shares.json");
        byte[] damaged = {91, 123, -1};
        Files.write(file, damaged);
        ShareStore store = new ShareStore(dir);
        assertThat(store.load()).isEmpty();
        store.save(List.of(entry("first")));
        store.save(List.of(entry("second")));
        try (var paths = Files.list(dir)) {
            var backups = paths.filter(p -> p.toString().endsWith(".bak")).toList();
            assertThat(backups).hasSize(1);
            assertThat(Files.readAllBytes(backups.get(0))).isEqualTo(damaged);
        }
        assertThat(store.load()).containsExactly(entry("second"));
    }

    @Test
    void invalidLimitsCannotBecomeUnlimitedWhileLegacyEntriesStillLoad(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("shares.json"), """
                [{"status":"SHARING","maxCopies":4294967296},
                 {"status":"SHARING","maxCopies":0.5},
                 {"status":"SHARING","finished":-1},
                 {"status":"SHARING","expiresAt":123},
                 {"status":"SHARING","maxCopies":"1"},
                 {"status":"SHARING","infoHash":"legacy","root":"r","torrent":"t","bytes":10}]
                """);
        assertThat(new ShareStore(dir).load()).extracting(ShareStore.Entry::infoHash).containsExactly("legacy");
    }

    @Test
    void concurrentWritesLeaveACompleteOwnerOnlyFileAndNoTemporaryFiles(@TempDir Path dir) throws Exception {
        ShareStore store = new ShareStore(dir);
        ShareStore.Entry first = entry("first");
        ShareStore.Entry second = entry("second");
        CyclicBarrier start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var writeFirst = workers.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                store.save(List.of(first));
                return null;
            });
            var writeSecond = workers.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                store.save(List.of(second));
                return null;
            });
            writeFirst.get(10, TimeUnit.SECONDS);
            writeSecond.get(10, TimeUnit.SECONDS);
        }

        assertThat(store.load()).isIn(List.of(first), List.of(second));
        Path saved = dir.resolve("shares.json");
        try (var files = Files.list(dir)) {
            assertThat(files.toList()).containsExactly(saved);
        }
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertThat(Files.getPosixFilePermissions(saved)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        }
    }

    private ShareStore.Entry entry(String name) {
        return new ShareStore.Entry(name, name, name + ".torrent", 100, ShareStatus.SHARING,
                ShareTerms.NONE, 0, "fixture", "cache/" + name);
    }
}
