import com.example.jtorrent.core.TorrentQueueManager;
import java.lang.management.ManagementFactory;
import java.util.Locale;

/** Measure one queue tick with four active downloads and the other entries waiting. No network. */
public class QueueTickBench {
    private static final class Download implements TorrentQueueManager.Queueable {
        boolean running;
        public boolean isComplete() { return false; }
        public boolean isRunning() { return running; }
        public void start() { running = true; }
        public void stop() { running = false; }
    }

    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var queue = new TorrentQueueManager(() -> 4, () -> 2, () -> 6, () -> 0L);
        int added = 0;
        System.out.println("count,trial,allocated_bytes,tick_us");
        for (int count : new int[] {100, 1000}) {
            while (added < count) {
                var key = Integer.toString(++added);
                queue.add(key, new Download());
                queue.request(key);
            }
            for (int trial = -5; trial < 9; trial++) {
                long before = bean.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (int i = 0; i < 20; i++) {
                    queue.process();
                }
                long elapsed = System.nanoTime() - start;
                long bytes = bean.getCurrentThreadAllocatedBytes() - before;
                if (queue.order().stream().filter(queue::isQueued).count() != count - 4) {
                    throw new AssertionError("incorrect waiting count");
                }
                if (trial >= 0) {
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%.3f%n", count, trial, bytes / 20, elapsed / 2e4);
                }
            }
        }
    }
}
