import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceSelectionStrategy;
import java.util.BitSet;
import java.util.Random;

/** Compare mixed seeder and partial-peer churn to direct counting, independent of the inventory representation. */
public class SeedInventoryCheck {
    public static void main(String[] args) {
        Random random = new Random(957321L);
        int comparisons = 0;
        for (int count : new int[] {1, 63, 64, 65, 511}) {
            var manager = new PieceManager(count, 16384, count * 16384L);
            BitSet[] peers = new BitSet[12];
            for (int step = 0; step < 4000; step++) {
                int p = random.nextInt(peers.length);
                String id = Integer.toString(p);
                switch (random.nextInt(5)) {
                    case 0 -> {
                        peers[p] = null;
                        manager.removePeer(id);
                    }
                    case 1 -> {
                        int piece = random.nextInt(count);
                        if (peers[p] != null) peers[p].set(piece);
                        manager.peerHasPiece(id, piece);
                        manager.peerHasPiece(id, piece);
                    }
                    default -> {
                        BitSet bits = new BitSet(count);
                        if (random.nextBoolean()) bits.set(0, count);
                        else for (int i = 0; i < count; i++) if (random.nextBoolean()) bits.set(i);
                        peers[p] = (BitSet) bits.clone();
                        manager.updatePeerBitfield(id, bits);
                        bits.flip(0, count);
                    }
                }
                var choices = new BitSet(count);
                int best = -1, low = Integer.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    int holders = 0;
                    for (BitSet peer : peers) if (peer != null && peer.get(i)) holders++;
                    if (holders == 0 || !random.nextBoolean()) continue;
                    choices.set(i);
                    if (holders < low) {
                        low = holders;
                        best = i;
                    }
                }
                int actual = manager.selectPiece(choices, PieceSelectionStrategy.RAREST_FIRST);
                if (actual != best) throw new AssertionError(count + "/" + step + ": " + actual + " != " + best);
                comparisons++;
            }
        }
        System.out.println(comparisons + " mixed inventory comparisons passed");
    }
}
