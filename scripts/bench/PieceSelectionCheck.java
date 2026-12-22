import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceSelectionStrategy;
import com.example.jtorrent.storage.PieceState;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;

/** Reference model for changing file priorities. Run with java -Xmx32m -cp <jar> scripts/bench/PieceSelectionCheck.java. */
public class PieceSelectionCheck {
    public static void main(String[] args) {
        var random = new Random(0x52c47L);
        for (int count : new int[]{1, 63, 64, 65, 257, 4097}) {
            var manager = new PieceManager(count, 16384, count * 16384L);
            int[] levels = new int[count];
            Arrays.fill(levels, 2);
            boolean[] complete = new boolean[count];
            for (int trial = 0; trial < 10000; trial++) {
                if (trial % 13 == 0) {
                    boolean reset = trial % 91 == 0;
                    for (int i = 0; i < count; i++) {
                        levels[i] = reset ? 2 : random.nextInt(4);
                    }
                    manager.setPieceLevels(reset ? null : levels);
                }
                int changed = random.nextInt(count);
                complete[changed] = random.nextBoolean();
                manager.setPieceState(changed, complete[changed] ? PieceState.COMPLETE : PieceState.MISSING);
                BitSet peer = new BitSet(count);
                BitSet excluded = new BitSet(count);
                int first = -1;
                int bestLevel = 0;
                int pick = -1;
                for (int i = 0; i < count; i++) {
                    if (random.nextBoolean()) peer.set(i);
                    if (random.nextBoolean()) excluded.set(i);
                    if (complete[i] || levels[i] == 0) continue;
                    if (first < 0) first = i;
                    if (!peer.get(i)) continue;
                    if (levels[i] > bestLevel) {
                        bestLevel = levels[i];
                        pick = -1;
                    }
                    if (levels[i] == bestLevel && pick < 0 && !excluded.get(i)) pick = i;
                }
                if (manager.isComplete() != (first < 0)
                        || manager.nextIncompletePiece(0, true) != first
                        || manager.needsAnyOf(peer) != (bestLevel > 0)
                        || manager.selectPiece(peer, PieceSelectionStrategy.SEQUENTIAL, excluded) != pick
                        || manager.selectPiece(peer, PieceSelectionStrategy.RAREST_FIRST, excluded) != pick) {
                    throw new AssertionError("count " + count + " trial " + trial);
                }
            }
        }
        System.out.println("60000 model comparisons passed");
    }
}
