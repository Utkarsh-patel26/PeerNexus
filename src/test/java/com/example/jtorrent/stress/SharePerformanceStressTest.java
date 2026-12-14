package com.example.jtorrent.stress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.PeerPathEvent;
import com.example.jtorrent.events.PieceCompletedEvent;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.net.PathKind;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.support.TorrentFixture;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Numbers for the share path, on loopback and through a relay on loopback. Run with {@code -Pstress}; every figure is
 * appended to {@code perf.report} (default {@code target/perf-report.txt}) as {@code key = value}.
 */
class SharePerformanceStressTest {

    private static final long MIB = 1024L * 1024;

    @TempDir
    Path tempDir;

    private RelayServer relay;
    private AppServices sender;
    private AppServices receiver;
    private NodeIdentity senderIdentity;
    private int senderPort;
    private final List<Long> firstPieceAt = new CopyOnWriteArrayList<>();
    private final List<PathAt> paths = new CopyOnWriteArrayList<>();
    private java.util.function.Consumer<PeerPathEvent> pathListener;
    private java.util.function.Consumer<PieceCompletedEvent> pieceListener;
    private volatile byte[] watching = new byte[0];

    private record PathAt(PathKind kind, long nanos) {
    }

    @BeforeEach
    void setUp() throws Exception {
        com.example.jtorrent.logging.Logger.setGlobalLevel("WARN");
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).webSocket(0, null, null)
                .ipRates(0, 0).bandwidth(0, 0));
        relay.start();
        senderPort = TorrentFixture.freePort();
        pathListener = event -> {
            if (java.util.Arrays.equals(event.getInfoHash(), watching)) {
                paths.add(new PathAt(event.getPath(), System.nanoTime()));
            }
        };
        pieceListener = event -> {
            if (java.util.Arrays.equals(event.getInfoHash(), watching) && event.isHashValid()
                    && firstPieceAt.isEmpty()) {
                firstPieceAt.add(System.nanoTime());
            }
        };
        EventBus.getInstance().subscribe(PeerPathEvent.class, pathListener);
        EventBus.getInstance().subscribe(PieceCompletedEvent.class, pieceListener);
    }

    @AfterEach
    void tearDown() {
        EventBus.getInstance().unsubscribe(PeerPathEvent.class, pathListener);
        EventBus.getInstance().unsubscribe(PieceCompletedEvent.class, pieceListener);
        if (receiver != null) {
            receiver.shutdown();
        }
        if (sender != null) {
            sender.shutdown();
        }
        relay.close();
    }

    private Config config(String name, boolean withRelay, long uploadCap) throws Exception {
        Config config = new Config();
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        config.setDownloadDirectory(Files.createDirectories(tempDir.resolve(name + "-dl")).toString());
        config.setPort(name.equals("sender") ? senderPort : TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setSeedAfterComplete(true);
        config.setMaxUploadBytesPerSec(uploadCap);
        if (withRelay) {
            config.setRelays(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        }
        return config;
    }

    private void start(boolean withRelay, long uploadCap) throws Exception {
        Config senderConfig = config("sender", withRelay, uploadCap);
        sender = AppServices.create(new ConfigStore(tempDir.resolve("sender.json")), senderConfig);
        sender.usePunchAddresses(() -> List.of(InetAddress.getLoopbackAddress()));
        Config receiverConfig = config("receiver", false, 0);
        receiver = AppServices.create(new ConfigStore(tempDir.resolve("receiver.json")), receiverConfig);
        receiver.usePunchAddresses(() -> List.of(InetAddress.getLoopbackAddress()));
        senderIdentity = new IdentityStore(Path.of(senderConfig.getStateDirectory())).loadOrCreate();
    }

    private static void randomFile(Path file, long length, long seed) throws IOException {
        Random random = new Random(seed);
        byte[] block = new byte[1 << 20];
        try (var out = Files.newOutputStream(file)) {
            for (long done = 0; done < length; done += block.length) {
                random.nextBytes(block);
                out.write(block, 0, (int) Math.min(block.length, length - done));
            }
        }
    }

    private static void record(String key, Object value) throws IOException {
        Path report = Path.of(System.getProperty("perf.report", "target/perf-report.txt"));
        if (report.getParent() != null) {
            Files.createDirectories(report.getParent());
        }
        String line = key + " = " + value + System.lineSeparator();
        Files.writeString(report, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.print("PERF " + line);
    }

    private String link(Share share, boolean viaRelay) {
        if (viaRelay) {
            // the sender registers with the relay once it has something to share
            await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
        }
        List<URI> relays = viaRelay ? List.of(URI.create("http://127.0.0.1:" + relay.webSocketPort())) : List.of();
        List<String> addresses = viaRelay ? List.of() : List.of("127.0.0.1:" + senderPort);
        return ShareLink.forShare(share, senderIdentity, relays, addresses).toPeerNexusUri();
    }

    /** What a transfer took: seconds from the request to the first piece, and bytes per second after that. */
    private record Transfer(double firstByteSeconds, double bytesPerSecond, double totalSeconds,
        long allocatedBytes, double peakBytesPerSecond) {
    }

    private Transfer receive(Share share, boolean viaRelay, long size, Path out) throws Exception {
        watching = ShareLink.parse(link(share, viaRelay)).infoHash();
        firstPieceAt.clear();
        paths.clear();
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory
                .getThreadMXBean();
        long allocatedBefore = allocated(threads);
        long started = System.nanoTime();
        String hash = new ShareReceiver(receiver.sessions()).receive(link(share, viaRelay), out);
        TorrentSession session = receiver.sessions().getSession(hash);
        java.util.List<long[]> samples = new java.util.ArrayList<>(); // {nanoTime, bytes}
        await().atMost(Duration.ofMinutes(25)).pollInterval(Duration.ofMillis(100)).until(() -> {
            samples.add(new long[] {System.nanoTime(), session.getTotalDownloadedBytes()});
            return session.isComplete();
        });
        long done = System.nanoTime();
        double peak = 0; // the best second: what the path can carry when nothing else in this one JVM is in its way
        for (int i = 0, j = 0; i < samples.size(); i++) {
            while (j < samples.size() && samples.get(j)[0] - samples.get(i)[0] < 1_000_000_000L) {
                j++;
            }
            if (j < samples.size()) {
                peak = Math.max(peak, (samples.get(j)[1] - samples.get(i)[1])
                        / ((samples.get(j)[0] - samples.get(i)[0]) / 1e9));
            }
        }
        long first = firstPieceAt.isEmpty() ? started : firstPieceAt.get(0);
        double sinceFirst = Math.max(1e-3, (done - first) / 1e9);
        return new Transfer((first - started) / 1e9, size / sinceFirst, (done - started) / 1e9,
                allocated(threads) - allocatedBefore, peak);
    }

    private static long allocated(com.sun.management.ThreadMXBean threads) {
        long total = 0;
        for (long id : threads.getAllThreadIds()) {
            long bytes = threads.getThreadAllocatedBytes(id);
            if (bytes > 0) {
                total += bytes;
            }
        }
        return total;
    }

    @Test
    @Timeout(value = 900, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void hashingThroughputOfASharedFile() throws Exception {
        start(false, 0);
        Path file = tempDir.resolve("hash.bin");
        randomFile(file, 1024 * MIB, 3);

        long started = System.nanoTime();
        sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(10, TimeUnit.MINUTES);
        double seconds = (System.nanoTime() - started) / 1e9;

        record("hash.file_mib", 1024);
        record("hash.mib_per_second", String.format("%.0f", 1024 / seconds));
        assertThat(1024 / seconds).as("MiB/s hashed").isGreaterThan(50);
    }

    @Test
    @Timeout(value = 900, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void directAndRelayThroughputAgainstTheRateCap() throws Exception {
        long cap = 16 * MIB;
        start(true, cap);
        Path file = tempDir.resolve("movie.bin");
        long size = 96 * MIB;
        randomFile(file, size, 5);
        Share direct = sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(60,
                TimeUnit.SECONDS);

        Transfer viaDirect = receive(direct, false, size, Files.createDirectories(tempDir.resolve("out-direct")));
        assertThat(Files.mismatch(file, tempDir.resolve("out-direct").resolve("movie.bin"))).isEqualTo(-1L);
        record("direct.cap_mib_per_second", cap / MIB);
        record("direct.mib_per_second", String.format("%.1f", viaDirect.bytesPerSecond() / MIB));
        record("direct.percent_of_cap", String.format("%.0f", 100.0 * viaDirect.bytesPerSecond() / cap));
        record("direct.first_byte_seconds", String.format("%.2f", viaDirect.firstByteSeconds()));
        record("direct.allocated_bytes_per_payload_byte", String.format("%.2f", (double) viaDirect.allocatedBytes()
                / size));
        assertThat(viaDirect.bytesPerSecond()).as("direct path against the cap").isGreaterThan(cap * 0.8);
    }

    @Test
    @Timeout(value = 900, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void relayThroughputFirstByteAndTheTimeToUpgradeToDirect() throws Exception {
        long cap = 16 * MIB;
        start(true, cap);
        Path file = tempDir.resolve("movie.bin");
        long size = 96 * MIB;
        randomFile(file, size, 6);
        Share share = sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(60,
                TimeUnit.SECONDS);

        Transfer viaRelay = receive(share, true, size, Files.createDirectories(tempDir.resolve("out-relay")));

        assertThat(Files.mismatch(file, tempDir.resolve("out-relay").resolve("movie.bin"))).isEqualTo(-1L);
        record("relay.mib_per_second", String.format("%.1f", viaRelay.bytesPerSecond() / MIB));
        record("relay.percent_of_cap", String.format("%.0f", 100.0 * viaRelay.bytesPerSecond() / cap));
        record("relay.first_byte_seconds", String.format("%.2f", viaRelay.firstByteSeconds()));
        long relayAt = paths.stream().filter(p -> p.kind() == PathKind.RELAY).mapToLong(PathAt::nanos).findFirst()
                .orElse(0);
        long punchedAt = paths.stream().filter(p -> p.kind() == PathKind.PUNCHED).mapToLong(PathAt::nanos).findFirst()
                .orElse(0);
        record("relay.paths_seen", paths.stream().map(p -> p.kind().name()).toList());
        assertThat(relayAt).as("the transfer starts on the relay").isPositive();
        assertThat(punchedAt).as("and moves to a punched connection while it runs").isPositive();
        double upgradeSeconds = (punchedAt - relayAt) / 1e9;
        record("upgrade.seconds_from_relay_to_direct", String.format("%.2f", upgradeSeconds));
        assertThat(upgradeSeconds).as("seconds from the relay to the direct connection").isLessThan(30);
        // the relay here has no bandwidth limit of its own, so this is what the relayed path itself can carry
        record("relay.peak_mib_per_second", String.format("%.1f", viaRelay.peakBytesPerSecond() / MIB));
        assertThat(viaRelay.peakBytesPerSecond()).as("relay path, best second").isGreaterThan(4 * MIB);
    }

    @Test
    @Timeout(value = 3600, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aFourGigabyteSparseFileOverDirectLoopbackAndTheRelayWithBoundedMemory() throws Exception {
        start(true, 0);
        long size = 4096 * MIB;
        Path file = tempDir.resolve("sparse.bin");
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(size);
        }
        Runtime runtime = Runtime.getRuntime();
        System.gc();
        long baseline = runtime.totalMemory() - runtime.freeMemory();
        AtomicLong peak = new AtomicLong();
        Thread sampler = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                peak.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(), Math::max);
                java.util.concurrent.locks.LockSupport.parkNanos(200_000_000L);
            }
        }, "heap-sampler");
        sampler.setDaemon(true);
        sampler.start();
        try {
            long hashStart = System.nanoTime();
            Share share = sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(20,
                    TimeUnit.MINUTES);
            record("sparse4g.hash_seconds", String.format("%.1f", (System.nanoTime() - hashStart) / 1e9));

            Transfer direct = receive(share, false, size, Files.createDirectories(tempDir.resolve("out-direct")));
            assertThat(Files.mismatch(file, tempDir.resolve("out-direct").resolve("sparse.bin"))).as("direct, byte for byte")
                    .isEqualTo(-1L);
            record("sparse4g.direct_mib_per_second", String.format("%.0f", direct.bytesPerSecond() / MIB));
            record("sparse4g.direct_total_seconds", String.format("%.1f", direct.totalSeconds()));
            deleteQuietly(tempDir.resolve("out-direct").resolve("sparse.bin"));

            receiver.sessions().removeTorrent(share.infoHash());
            // forget that the first transfer finished, or the second would be taken for a complete download
            Files.deleteIfExists(Path.of(receiver.config().getStateDirectory())
                    .resolve(share.infoHash() + ".state"));
            Transfer viaRelay = receive(share, true, size, Files.createDirectories(tempDir.resolve("out-relay")));
            assertThat(Files.mismatch(file, tempDir.resolve("out-relay").resolve("sparse.bin"))).as("relay, byte for byte")
                    .isEqualTo(-1L);
            record("sparse4g.relay_mib_per_second", String.format("%.0f", viaRelay.bytesPerSecond() / MIB));
            record("sparse4g.relay_total_seconds", String.format("%.1f", viaRelay.totalSeconds()));
        } finally {
            sampler.interrupt();
        }
        record("sparse4g.heap_growth_mib", (peak.get() - baseline) / MIB);
        assertThat(peak.get() - baseline).as("heap growth over both transfers of 4 GiB").isLessThan(700 * MIB);
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // the next run's temporary folder is removed with the test
        }
    }

    @Test
    @Timeout(value = 900, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aThousandSmallFilesArriveIntact() throws Exception {
        start(false, 0);
        Path folder = Files.createDirectories(tempDir.resolve("many"));
        Random random = new Random(9);
        long total = 0;
        for (int i = 0; i < 1000; i++) {
            Path sub = Files.createDirectories(folder.resolve("d" + (i % 25)));
            byte[] data = new byte[1 + random.nextInt(24_000)];
            random.nextBytes(data);
            Files.write(sub.resolve("f" + i + ".bin"), data);
            total += data.length;
        }
        long shareStart = System.nanoTime();
        Share share = sender.shares().createShare(folder, ShareOptions.defaults(), null).result().get(120,
                TimeUnit.SECONDS);
        record("files1000.share_seconds", String.format("%.2f", (System.nanoTime() - shareStart) / 1e9));

        Transfer transfer = receive(share, false, total, Files.createDirectories(tempDir.resolve("out")));

        record("files1000.total_bytes", total);
        record("files1000.receive_seconds", String.format("%.1f", transfer.totalSeconds()));
        try (var walk = Files.walk(folder)) {
            for (Path source : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                assertThat(Files.mismatch(source, tempDir.resolve("out").resolve("many").resolve(folder.relativize(source))))
                        .as(source.toString()).isEqualTo(-1L);
            }
        }
    }

    @Test
    @Timeout(value = 1200, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void tenRecipientsAtOnceAllGetTheFileIntact() throws Exception {
        start(false, 0);
        Path file = tempDir.resolve("movie.bin");
        long size = 128 * MIB;
        randomFile(file, size, 12);
        Share share = sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(60,
                TimeUnit.SECONDS);
        String link = link(share, false);
        List<AppServices> receivers = new ArrayList<>();
        List<TorrentSession> sessions = new ArrayList<>();
        long started = System.nanoTime();
        try {
            for (int i = 0; i < 10; i++) {
                Config config = config("r" + i, false, 0);
                AppServices services = AppServices.create(new ConfigStore(tempDir.resolve("r" + i + ".json")), config);
                receivers.add(services);
                Path out = Files.createDirectories(tempDir.resolve("out" + i));
                String hash = new ShareReceiver(services.sessions()).receive(link, out);
                sessions.add(services.sessions().getSession(hash));
            }
            for (TorrentSession session : sessions) {
                await().atMost(Duration.ofMinutes(15)).pollInterval(Duration.ofMillis(200)).until(session::isComplete);
            }
            double seconds = (System.nanoTime() - started) / 1e9;
            record("recipients10.seconds_for_all", String.format("%.1f", seconds));
            record("recipients10.aggregate_mib_per_second", String.format("%.0f", 10 * size / MIB / seconds));
            for (int i = 0; i < 10; i++) {
                assertThat(Files.mismatch(file, tempDir.resolve("out" + i).resolve("movie.bin"))).as("recipient " + i)
                        .isEqualTo(-1L);
            }
        } finally {
            receivers.forEach(AppServices::shutdown);
        }
    }
}
