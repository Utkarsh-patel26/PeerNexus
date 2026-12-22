import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.web.TorrentController;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.util.Locale;

/** HotSpot allocation and latency of GET /api/torrents serialization. Sessions never start. */
public class QueueBench {
    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var folder = Files.createTempDirectory("queue-bench");
        Config config = new Config();
        config.setStateDirectory(folder.toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        var manager = new TorrentSessionManager(config);
        try {
            var controller = new TorrentController(manager);
            int queued = 0;
            System.out.println("count,trial,allocated_bytes,list_ms,characters");
            for (int size : new int[]{100, 1000}) {
                while (queued < size) {
                    String hash = String.format(Locale.ROOT, "%040x", ++queued);
                    manager.addTorrent("magnet:?xt=urn:btih:" + hash, folder.toString(), session -> { });
                }
                for (int trial = -4; trial < 9; trial++) {
                    long before = bean.getCurrentThreadAllocatedBytes();
                    long start = System.nanoTime();
                    String json = controller.list();
                    long elapsed = System.nanoTime() - start;
                    long allocated = bean.getCurrentThreadAllocatedBytes() - before;
                    if (json.split("queuePosition", -1).length != size + 1) {
                        throw new AssertionError("missing positions");
                    }
                    if (trial >= 0) {
                        System.out.printf(Locale.ROOT, "%d,%d,%d,%.3f,%d%n", size, trial, allocated,
                                elapsed / 1e6, json.length());
                    }
                }
            }
        } finally {
            manager.shutdown();
            Files.deleteIfExists(folder);
        }
    }
}
