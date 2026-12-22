import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.peer.MetadataMessage;
import com.example.jtorrent.peer.MetadataServer;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;

/** HotSpot allocation and elapsed cost for v1 parsing and BEP 9 responses, without sockets or disk. */
public class MetadataBench {
    private static volatile TorrentFile keep;

    private static Function<TorrentFile, MetadataServer> serverFactory() {
        try {
            // Link the production constructor when present. Older jars take a snapshot on each request.
            var constructor = MetadataServer.class.getConstructor(TorrentFile.class);
            return torrent -> {
                try {
                    return constructor.newInstance(torrent);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            };
        } catch (NoSuchMethodException original) {
            return torrent -> new MetadataServer(torrent.infoBytes());
        }
    }

    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        int count = 100_000;
        byte[] hashes = new byte[count * 20];
        new Random(42).nextBytes(hashes);
        byte[] info = BencodeParser.encode(Map.of("name", "bench", "piece length", 16384,
                "pieces", hashes, "length", count * 16384L));
        byte[] encoded = BencodeParser.encode(Map.of("info", new BencodeParser(info).parse()));
        var create = serverFactory();
        int block = MetadataMessage.PIECE_SIZE;
        int requests = (info.length + block - 1) / block;
        System.out.println("parse_bytes,parse_ms,requests,serve_bytes,serve_ms");
        for (int trial = -2; trial < 7; trial++) {
            long before = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            keep = TorrentFile.parse(encoded);
            long elapsed = System.nanoTime() - start;
            long parsed = bean.getCurrentThreadAllocatedBytes() - before;
            if (keep.pieceCount() != count || !Arrays.equals(keep.infoBytes(), info)) {
                throw new AssertionError("metadata changed");
            }
            before = bean.getCurrentThreadAllocatedBytes();
            start = System.nanoTime();
            for (int n = 0; n < requests; n++) {
                var reply = create.apply(keep).answer(MetadataMessage.createRequest(n), n);
                byte[] data = reply.getData();
                if (reply.getPiece() != n || reply.getTotalSize() != info.length
                        || !Arrays.equals(info, n * block, Math.min(info.length, (n + 1) * block), data, 0, data.length)) {
                    throw new AssertionError("incorrect reply " + n);
                }
            }
            long served = System.nanoTime() - start;
            long allocated = bean.getCurrentThreadAllocatedBytes() - before;
            if (trial >= 0) {
                System.out.printf(Locale.ROOT, "%d,%.3f,%d,%d,%.3f%n", parsed, elapsed / 1e6,
                        requests, allocated, served / 1e6);
            }
        }
    }
}
