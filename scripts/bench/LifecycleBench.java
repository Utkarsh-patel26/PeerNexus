import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSessionManager;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Count retained platform threads after opening and closing isolated engine managers in one JVM. */
public class LifecycleBench {
    private static long threadsNamed(String name) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals(name)).count();
    }

    public static void main(String[] args) throws Exception {
        var folder = Files.createTempDirectory("pn-lifetime");
        Config config = new Config();
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setStateDirectory(folder.toString());
        config.setRelays(List.of());
        boolean sharing = List.of(args).contains("--shares");
        String threadName = sharing ? "Periodic-Task" : "PeerConnectionManager-Cleanup";
        long start = threadsNamed(threadName);
        try {
            for (int i = 1; i <= 25; i++) {
                if (sharing) {
                    var services = AppServices.create(new ConfigStore(folder.resolve("config.json")), config);
                    services.shares();
                    services.shutdown();
                } else {
                    var manager = new TorrentSessionManager(config);
                    manager.shutdown();
                }
                if (i % 5 == 0) {
                    TimeUnit.MILLISECONDS.sleep(100);
                    System.out.printf("%s,%d,%d%n", sharing ? "share-service" : "lifetime", i,
                            threadsNamed(threadName) - start);
                }
            }
        } finally {
            Files.deleteIfExists(folder);
        }
    }
}
