import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Run with java -cp path/to/peernexus.jar scripts/bench/StorageBench.java. HotSpot only. */
public class StorageBench {
    private static volatile PieceManager keep;
    private static final int PIECES = 500_000;
    private static final int FILES = 10_000;

    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        Path dir = Files.createTempDirectory("pn-storage-");
        boolean nested = List.of(args).contains("--nested");
        String prefix = nested ? "content/" : "";
        List<FileEntry> files = new ArrayList<>();
        for (int i = 0; i < FILES; i++) {
            files.add(new FileEntry(prefix + "file-" + i, 4096));
        }
        try (DiskManager disk = new DiskManager(dir, files, 4096, FILES, FILES * 4096L)) {
            byte[] data = new byte[4096];
            data[0] = 42;
            for (int i = FILES - 32; i < FILES; i++) {
                disk.writeBlock(i, 0, data);
            }
            System.out.println("piece_init_bytes,piece_init_ms,complete_bitfield_100_ms,tail_reads_10000_ms,tail_reads_bytes");
            for (int trial = -2; trial < 7; trial++) {
                long before = bean.getCurrentThreadAllocatedBytes();
                long t = System.nanoTime();
                keep = new PieceManager(PIECES, 1048576, 1048576L * PIECES);
                long initialized = System.nanoTime();
                long bytes = bean.getCurrentThreadAllocatedBytes() - before;
                long start = System.nanoTime();
                for (int i = 0; i < 100; i++) {
                    if (!keep.getCompleteBitfield().isEmpty()) {
                        throw new AssertionError();
                    }
                }
                long mid = System.nanoTime();
                long beforeReads = bean.getCurrentThreadAllocatedBytes();
                for (int i = 0; i < 10000; i++) {
                    if (disk.readBlock(FILES - 1 - (i % 32), 0, 64)[0] != 42) {
                        throw new AssertionError();
                    }
                }
                long readBytes = bean.getCurrentThreadAllocatedBytes() - beforeReads;
                long end = System.nanoTime();
                if (trial >= 0) {
                    System.out.printf(java.util.Locale.ROOT, "%d,%.3f,%.3f,%.3f,%d%n", bytes,
                            (initialized - t) / 1e6, (mid - start) / 1e6, (end - mid) / 1e6, readBytes);
                }
            }
        } finally {
            for (int i = FILES - 32; i < FILES; i++) {
                Files.deleteIfExists(dir.resolve(prefix + "file-" + i));
            }
            if (nested) {
                Files.deleteIfExists(dir.resolve("content"));
            }
            Files.delete(dir);
        }
    }
}
