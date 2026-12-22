import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceSelectionStrategy;
import java.lang.management.ManagementFactory;
import java.util.BitSet;

/** java -Xmx128m -cp <jar> scripts/bench/SeedInventoryBench.java */
public class SeedInventoryBench {
    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        System.out.println("pieces,mode,trial,ns_per_join_leave,allocated_bytes_per_join_leave,ns_per_pick");
        for (int size : new int[] {1024, 131072}) {
            for (String mode : new String[] {"seed", "partial"}) {
                var manager = new PieceManager(size, 16384, 16384L * size);
                var all = new BitSet(size);
                all.set(0, size);
                var incoming = (BitSet) all.clone();
                if (mode.equals("partial")) incoming.clear(17);
                manager.updatePeerBitfield("permanent", all);
                manager.updatePeerBitfield("second", incoming);
                int cycles = size == 1024 ? 500 : 16;
                for (int trial = -5; trial < 9; trial++) {
                    long allocated = bean.getCurrentThreadAllocatedBytes();
                    long start = System.nanoTime();
                    for (int i = 0; i < cycles; i++) {
                        manager.updatePeerBitfield("joining", incoming);
                        manager.removePeer("joining");
                    }
                    long ns = System.nanoTime() - start;
                    allocated = bean.getCurrentThreadAllocatedBytes() - allocated;
                    start = System.nanoTime();
                    for (int i = 0; i < 500; i++) {
                        int pick = manager.selectPiece(all, PieceSelectionStrategy.RAREST_FIRST);
                        if (pick != (mode.equals("seed") ? 0 : 17)) throw new AssertionError(pick);
                    }
                    long pickNs = System.nanoTime() - start;
                    if (trial >= 0) System.out.printf("%d,%s,%d,%d,%d,%d%n", size, mode, trial,
                            ns / cycles, allocated / cycles, pickNs / 500);
                }
            }
        }
    }
}
