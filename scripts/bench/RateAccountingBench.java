import com.example.jtorrent.core.SlidingRate;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.scheduler.Choker;
import com.example.jtorrent.scheduler.PeerStats;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/** Measure transfer and seeding rates on a deterministic five-second clock, without I/O. */
public class RateAccountingBench {
    private static final int PEERS = 96;
    private static final int BLOCKS_PER_PEER = 4096;
    private static final int BLOCK_BYTES = 16384;

    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        int blocksPerMillisecond = List.of(args).contains("--spread") ? 1 : 32;
        System.out.println("trial,record_bytes,record_us,choke_bytes,choke_us");
        for (int trial = -6; trial < 11; trial++) {
            var clock = new AtomicLong(0);
            var total = new SlidingRate(clock::get, 5000);
            var choker = new Choker(4, Logger.getLogger("rate-bench"), clock::get, new Random(1));
            var peers = new PeerStats[PEERS];
            for (int i = 0; i < PEERS; i++) {
                peers[i] = choker.addPeer("peer-" + i);
                peers[i].setPeerInterested(true);
            }
            long startBytes = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int block = 0; block < BLOCKS_PER_PEER; block++) {
                clock.set(block / blocksPerMillisecond);
                for (int i = 0; i < PEERS; i++) {
                    int bytes = BLOCK_BYTES - i;
                    peers[i].recordUpload(bytes);
                    total.record(bytes);
                }
            }
            long recordNanos = System.nanoTime() - start;
            long recordBytes = bean.getCurrentThreadAllocatedBytes() - startBytes;
            long expected = (long) BLOCKS_PER_PEER * PEERS * (2L * BLOCK_BYTES - PEERS + 1) / 2;
            if (total.bytesInWindow() != expected) {
                throw new AssertionError("wrong window sum");
            }
            startBytes = bean.getCurrentThreadAllocatedBytes();
            start = System.nanoTime();
            for (int round = 0; round < 20; round++) {
                choker.runChokingAlgorithm(true);
            }
            long chokeNanos = System.nanoTime() - start;
            long chokeBytes = bean.getCurrentThreadAllocatedBytes() - startBytes;
            if (!choker.getRegularUnchokedPeers().equals(java.util.Set.of("peer-0", "peer-1", "peer-2", "peer-3"))) {
                throw new AssertionError("wrong unchoke ranking");
            }
            clock.addAndGet(5000);
            if (total.bytesInWindow() != 0) {
                throw new AssertionError("window did not expire");
            }
            if (trial >= 0) {
                System.out.printf(Locale.ROOT, "%d,%d,%.3f,%d,%.3f%n", trial, recordBytes, recordNanos / 1000.0,
                    chokeBytes / 20, chokeNanos / 20000.0);
            }
        }
    }
}
