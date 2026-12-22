import com.example.jtorrent.parser.PathSanitizer;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** Compare the time and allocation cost of assigning distinct paths to repeated names. */
public final class PathImportBench {

    private PathImportBench() {
    }

    public static void main(String[] args) throws NoSuchAlgorithmException {
        int count = args.length == 0 ? 512 : Integer.parseInt(args[0]);
        var paths = Collections.nCopies(count, List.of("folder", "trace.txt"));
        var memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();

        var digest = MessageDigest.getInstance("SHA-256");
        System.out.println("trial,files,allocated_bytes,elapsed_millis,ordered_paths_sha256");
        for (int trial = -2; trial < 7; trial++) {
            long start = System.nanoTime();
            long allocated = memory.getCurrentThreadAllocatedBytes();
            var result = PathSanitizer.all(paths, PathSanitizer.TargetOs.WINDOWS);
            long elapsed = System.nanoTime() - start;
            long bytes = memory.getCurrentThreadAllocatedBytes() - allocated;
            if (result.paths().stream().distinct().count() != count) {
                throw new AssertionError("Collision resolution did not preserve every entry");
            }
            if (trial >= 0) {
                for (var path : result.paths()) {
                    digest.update(String.join("/", path).getBytes(StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                }
                System.out.printf(Locale.ROOT, "%d,%d,%d,%.3f,%s%n", trial, count, bytes, elapsed / 1e6,
                        HexFormat.of().formatHex(digest.digest()));
            }
        }
    }
}
