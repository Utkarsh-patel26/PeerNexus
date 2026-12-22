import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TransferStatsEvent;
import com.example.jtorrent.web.WebSocketStatsPublisher;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

/** Measures publisher work with the daemon running without any open UI tabs. */
public final class WebEventBench {

    private static final int EVENTS = 100_000;

    private WebEventBench() {
    }

    public static void main(String[] args) {
        ThreadMXBean thread = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().threadId();
        WebSocketStatsPublisher publisher = new WebSocketStatsPublisher(0);
        publisher.start();
        if (!publisher.isRunning()) {
            throw new IllegalStateException("Could not start the publisher");
        }
        try {
            var sample = new TransferStatsEvent(new byte[20], 4_194_304, 262_144,
                    6_553_600, 1_048_576, 4, 30.0);
            var events = EventBus.getInstance();
            System.out.println("trial,events,allocated_bytes,elapsed_millis");
            for (int trial = -2; trial < 7; trial++) {
                long start = System.nanoTime();
                long initialBytes = thread.getThreadAllocatedBytes(id);
                for (int i = 0; i < EVENTS; i++) {
                    events.publish(sample);
                }
                long allocated = thread.getThreadAllocatedBytes(id) - initialBytes;
                if (trial >= 0) {
                    System.out.printf(java.util.Locale.ROOT, "%d,%d,%d,%.3f%n",
                            trial, EVENTS, allocated, (System.nanoTime() - start) / 1e6);
                }
            }
        } finally {
            publisher.stop();
        }
    }
}
