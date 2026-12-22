import com.example.jtorrent.storage.BlockRequest;
import com.example.jtorrent.storage.BlockRequestTracker;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.util.Locale;

/** Exercises 2 GiB worth of 16 KiB request bookkeeping without payload I/O. */
public class BlockTrackerBench {
    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var peers = new InetSocketAddress[8];
        for (int i = 0; i < peers.length; i++) {
            peers[i] = new InetSocketAddress("127.0.0.1", 6000 + i);
        }
        System.out.println("trial,allocated_bytes,elapsed_us");
        for (int trial = -6; trial < 11; trial++) {
            var tracker = new BlockRequestTracker();
            long bytes = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int piece = 0; piece < 1024; piece++) {
                for (int i = 0; i < 128; i++) {
                    var request = new BlockRequest(piece, i * 16384, 16384, peers[i % 8], 1);
                    if (!tracker.addRequest(request)) {
                        throw new AssertionError("reservation");
                    }
                }
                for (int i = 0; i < 128; i++) {
                    int offset = i * 16384;
                    var peer = peers[i % 8];
                    var request = tracker.findRequest(piece, offset, peer);
                    if (request == null || !tracker.fulfillBlock(piece, offset, peer).isEmpty()
                            || !request.isFulfilled()) {
                        throw new AssertionError("delivery");
                    }
                }
                if (tracker.getTotalRequestCount() != 0) {
                    throw new AssertionError("pending requests");
                }
            }
            long nanos = System.nanoTime() - start;
            long allocated = bean.getCurrentThreadAllocatedBytes() - bytes;
            if (trial >= 0) {
                System.out.printf(Locale.ROOT, "%d,%d,%.3f%n", trial, allocated, nanos / 1000.0);
            }
        }
    }
}
