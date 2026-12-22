import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.MetadataFetcher;
import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.support.FakeSeeder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Use the shaded jar plus its test-classes directory. One loopback BEP 9 exchange per trial. */
public class MagnetBench {
    public static void main(String[] args) throws Exception {
        var config = new Config();
        config.setMetadataConnectRetries(0);
        config.setDhtEnabled(false);
        System.out.println("bytes,trial,fetch_ms");
        for (int count : new int[]{8, 16384}) {
            byte[] info = BencodeParser.encode(Map.of("name", "fixture", "piece length", 16384,
                    "pieces", new byte[count * 20], "length", count * 16384L));
            byte[] hash = MessageDigest.getInstance("SHA-1").digest(info);
            try (var seeder = new FakeSeeder(hash, new byte[16384], 16384).withMetadata(info)) {
                for (int i = -2; i < 7; i++) {
                    var fetcher = new MetadataFetcher(hash, new byte[20], config, Logger.getLogger("magnet-bench"));
                    long start = System.nanoTime();
                    byte[] received = fetcher.fetchMetadata(List.of(seeder.address()));
                    long elapsed = System.nanoTime() - start;
                    if (!Arrays.equals(info, received)) {
                        throw new AssertionError("received incorrect metadata");
                    }
                    if (i >= 0) {
                        System.out.printf(Locale.ROOT, "%d,%d,%.3f%n", info.length, i, elapsed / 1e6);
                    }
                }
            }
        }
    }
}
