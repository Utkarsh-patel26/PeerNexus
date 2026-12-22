import com.example.jtorrent.storage.*;
import java.util.BitSet;
import java.lang.management.ManagementFactory;

/** Run with java -Xmx128m -cp <jar> scripts/bench/PieceSelectionBench.java */
public class PieceSelectionBench {
    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        System.out.println("pieces,mode,trial,ns_per_pick,bytes_per_pick,ns_per_completion_check");
        for (int size : new int[]{1024, 131072}) {
            for (String mode : new String[]{"unset", "uniform", "selective"}) {
                var manager = new PieceManager(size, 16384, size * 16384L);
                var seed = new BitSet(size);
                seed.set(0, size);
                int first = mode.equals("selective") ? size * 3 / 4 : 0;
                if (!mode.equals("unset")) {
                    int[] levels = new int[size];
                    java.util.Arrays.fill(levels, first, size, 2);
                    manager.setPieceLevels(levels);
                }
                manager.updatePeerBitfield("seed", seed);
                BitSet excluded = new BitSet(size);
                for (int trial = -5; trial < 9; trial++) {
                    int picks = 2000;
                    long before = bean.getCurrentThreadAllocatedBytes();
                    long start = System.nanoTime();
                    for (int i = 0; i < picks; i++) {
                        excluded.set(first, (i & 1) == 0);
                        int got = manager.selectPiece(seed, PieceSelectionStrategy.RAREST_FIRST, excluded);
                        if (got != first + 1 - (i & 1)) throw new AssertionError(got);
                    }
                    long elapsed = System.nanoTime() - start;
                    long allocation = bean.getCurrentThreadAllocatedBytes() - before;
                    start = System.nanoTime();
                    for (int i = 0; i < 100; i++) {
                        if (manager.isComplete()) throw new AssertionError();
                    }
                    long check = System.nanoTime() - start;
                    if (trial >= 0) System.out.printf("%d,%s,%d,%d,%d,%d%n", size, mode, trial,
                            elapsed / picks, allocation / picks, check / 100);
                }
            }
        }
    }
}
