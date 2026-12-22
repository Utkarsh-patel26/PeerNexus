import com.example.jtorrent.core.EndgameManager;
import com.example.jtorrent.storage.*;
import java.net.InetSocketAddress;
import java.util.BitSet;

/** Measure the endgame search with a single outstanding piece after a long skipped prefix. */
public class SelectiveEndgameBench {
    public static void main(String[] args) {
        int last = 131071;
        int block = PieceManager.BLOCK_SIZE;
        var pieces = new PieceManager(last + 1, block, (last + 1L) * block);
        int[] priorities = new int[last + 1];
        priorities[last] = 1;
        pieces.setPieceLevels(priorities);
        var requests = new BlockRequestTracker();
        var endgame = new EndgameManager(pieces, requests);
        var first = new InetSocketAddress("127.0.0.1", 6881);
        var second = new InetSocketAddress("127.0.0.1", 6882);
        requests.addRequest(new BlockRequest(last, 0, block, first));
        if (!endgame.update()) throw new AssertionError();
        BitSet seed = new BitSet();
        seed.set(0, last + 1);
        System.out.println("trial,ns_per_duplicate_search");
        for (int trial = -5; trial < 9; trial++) {
            long start = System.nanoTime();
            for (int i = 0; i < 50; i++) {
                var next = endgame.duplicateBlockFor(second, seed).orElseThrow();
                if (next.pieceIndex() != last) throw new AssertionError();
            }
            long elapsed = System.nanoTime() - start;
            if (trial >= 0) System.out.println(trial + "," + elapsed / 50);
        }
    }
}
