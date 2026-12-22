import com.example.jtorrent.storage.BlockInfo;
import com.example.jtorrent.storage.PieceManager;
import java.lang.management.ManagementFactory;
import java.util.BitSet;

/** Compare the previous eager scheduler loop and the streaming path in the same JVM. */
public final class StreamPriorityBench {
    private static BlockInfo eager(PieceManager pieces, BitSet peer, PieceManager.BlockFilter skip) {
        for (int piece : pieces.getPriorityCandidates(peer)) {
            BlockInfo block = pieces.nextMissingBlock(piece, skip);
            if (block != null) return block;
        }
        return null;
    }

    public static void main(String[] args) {
        var memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var pieces = new PieceManager(4096, 16384, 4096L * 16384);
        var peer = new BitSet();
        peer.set(0, 4096);
        System.out.println("window,available,mode,trial,ns_per_block,bytes_per_block");
        for (int window : new int[] {8, 128, 1024}) {
            var priority = new BitSet();
            priority.set(2048, 2048 + window);
            pieces.setPriorityPieces(priority);
            for (boolean first : new boolean[] {true, false}) {
                int target = first ? 2048 : 2048 + window - 1;
                PieceManager.BlockFilter skip = (i, offset) -> i < target;
                int count = 32768 / window;
                for (int t = -8; t < 12; t++) {
                    for (int run = 0; run < 2; run++) {
                        boolean original = (t & 1) == run;
                        long before = memory.getCurrentThreadAllocatedBytes();
                        long start = System.nanoTime();
                        for (int i = 0; i < count; i++) {
                            var block = original ? eager(pieces, peer, skip) : pieces.nextPriorityBlock(peer, skip);
                            if (block == null || block.pieceIndex() != target) throw new AssertionError(target);
                        }
                        long duration = System.nanoTime() - start;
                        long bytes = memory.getCurrentThreadAllocatedBytes() - before;
                        if (t >= 0) System.out.printf("%d,%s,%s,%d,%d,%d%n", window, first ? "first" : "last",
                                original ? "list" : "direct", t, duration / count, bytes / count);
                    }
                }
            }
        }
    }
}
