import com.example.jtorrent.core.TransferStats;
import com.example.jtorrent.core.UploadHandler;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Measures cached disk reads, frame construction and upload accounting without sockets. */
public class UploadFrameBench {
    private static final int BLOCK = PieceManager.BLOCK_SIZE;
    private static final int BLOCKS = 16;
    private static final int SENDS = 8192;

    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        Path directory = Files.createTempDirectory("pn-upload-frame-");
        Path payload = directory.resolve("payload.bin");
        byte[] data = new byte[BLOCK * BLOCKS];
        new Random(42).nextBytes(data);
        ByteCountingPeer peer = new ByteCountingPeer();
        MessageDigest expected = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < SENDS; i++) {
            int from = i % BLOCKS * BLOCK;
            expected.update(data, from, BLOCK);
        }
        String expectedDigest = HexFormat.of().formatHex(expected.digest());
        List<FileEntry> files = List.of(new FileEntry("payload.bin", data.length));
        try (DiskManager disk = new DiskManager(directory, files, data.length, 1, data.length)) {
            Files.write(payload, data);
            PieceManager pieces = new PieceManager(1, data.length, data.length);
            pieces.setPieceState(0, PieceState.COMPLETE);
            Logger logger = Logger.getLogger(UploadFrameBench.class);
            var stats = new TransferStats(logger, "bench");
            var handler = new UploadHandler(disk, pieces, stats, logger);
            InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);
            System.out.println("blocks,allocated_bytes,elapsed_ms,sha256");
            for (int trial = -3; trial < 7; trial++) {
                long sent = stats.getUploadedBytes();
                long bytes = bean.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (int i = 0; i < SENDS; i++) {
                    if (!handler.sendPiece(peer, address, 0, i % BLOCKS * BLOCK, BLOCK, null, null)) {
                        throw new AssertionError("Upload rejected at block " + i);
                    }
                }
                double elapsed = (System.nanoTime() - start) / 1e6;
                long allocated = bean.getCurrentThreadAllocatedBytes() - bytes;
                String actual = HexFormat.of().formatHex(peer.digest.digest());
                if (!expectedDigest.equals(actual) || stats.getUploadedBytes() - sent != (long) SENDS * BLOCK) {
                    throw new AssertionError("Upload bytes or accounting differ");
                }
                if (trial >= 0) {
                    System.out.printf(Locale.ROOT, "%d,%d,%.3f,%s%n", SENDS, allocated, elapsed, actual);
                }
            }
        } finally {
            Files.deleteIfExists(payload);
            Files.delete(directory);
        }
    }

    private static class ByteCountingPeer extends PeerConnection {
        final MessageDigest digest;

        ByteCountingPeer() throws Exception {
            super(new byte[20], new byte[20]);
            digest = MessageDigest.getInstance("SHA-256");
        }

        @Override
        public void send(Message message) {
            int start = message.payloadOffset() + 8;
            digest.update(message.payloadArray(), start, message.payloadSize() - 8);
        }
    }
}
