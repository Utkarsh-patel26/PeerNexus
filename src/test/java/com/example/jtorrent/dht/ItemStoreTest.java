package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class ItemStoreTest {

    @TempDir
    Path tempDir;

    private final AtomicLong now = new AtomicLong();
    private NodeIdentity identity;
    private ItemStore store;

    @BeforeEach
    void setUp() throws Exception {
        identity = new IdentityStore(tempDir.resolve("a")).loadOrCreate();
        store = new ItemStore(now::get, 3, 2 * 60 * 60 * 1000L);
    }

    private MutableItem item(byte[] salt, String value, long seq) {
        return MutableItem.sign(identity, salt, value.getBytes(), seq);
    }

    @Test
    void aSignedItemIsStoredAndFoundByItsTarget() {
        MutableItem item = item(new byte[0], "one", 1);

        assertThat(store.put(item)).isEqualTo(ItemStore.Outcome.STORED);

        assertThat(store.get(item.target())).hasValueSatisfying(found -> {
            assertThat(found.value()).isEqualTo("one".getBytes());
            assertThat(found.seq()).isEqualTo(1);
        });
    }

    @Test
    void aHigherSequenceNumberReplacesAndALowerOneIsRefusedWithoutHarm() {
        MutableItem first = item(new byte[0], "five", 5);
        store.put(first);

        assertThat(store.put(item(new byte[0], "three", 3))).isEqualTo(ItemStore.Outcome.SEQUENCE_TOO_LOW);
        assertThat(store.get(first.target()).orElseThrow().value()).isEqualTo("five".getBytes());

        assertThat(store.put(item(new byte[0], "six", 6))).isEqualTo(ItemStore.Outcome.STORED);
        assertThat(store.get(first.target()).orElseThrow().value()).isEqualTo("six".getBytes());
    }

    @Test
    void theSameSequenceNumberWithTheSameValueIsARefreshButAnotherValueIsRefused() {
        store.put(item(new byte[0], "same", 4));

        assertThat(store.put(item(new byte[0], "same", 4))).isEqualTo(ItemStore.Outcome.STORED);
        assertThat(store.put(item(new byte[0], "other", 4))).isEqualTo(ItemStore.Outcome.SEQUENCE_TOO_LOW);
    }

    @Test
    void aForgedSignatureIsRefusedAndStoresNothing() {
        MutableItem real = item(new byte[0], "real", 1);
        MutableItem forged = new MutableItem(real.key(), real.salt(), "fake".getBytes(), 2, real.signature());

        assertThat(store.put(forged)).isEqualTo(ItemStore.Outcome.BAD_SIGNATURE);

        assertThat(store.size()).isZero();
    }

    @Test
    void oversizedValuesSaltsAndKeysAreRefusedBeforeAnythingIsChecked() {
        assertThat(store.put(item(new byte[0], "x".repeat(MutableItem.MAX_VALUE + 1), 1)))
                .isEqualTo(ItemStore.Outcome.VALUE_TOO_BIG);
        assertThat(store.put(item(new byte[MutableItem.MAX_SALT + 1], "x", 1)))
                .isEqualTo(ItemStore.Outcome.SALT_TOO_BIG);
        assertThat(store.put(new MutableItem(new byte[31], new byte[0], "x".getBytes(), 1, new byte[64])))
                .isEqualTo(ItemStore.Outcome.BAD_KEY);
        assertThat(store.put(item(new byte[0], "x".repeat(MutableItem.MAX_VALUE), 1))).as("exactly the limit")
                .isEqualTo(ItemStore.Outcome.STORED);
    }

    @Test
    void theStoreNeverHoldsMoreThanItsCapacityAndDropsTheOldest() {
        MutableItem a = item("a".getBytes(), "1", 1);
        MutableItem b = item("b".getBytes(), "1", 1);
        MutableItem c = item("c".getBytes(), "1", 1);
        MutableItem d = item("d".getBytes(), "1", 1);
        store.put(a);
        now.addAndGet(10);
        store.put(b);
        now.addAndGet(10);
        store.put(c);
        now.addAndGet(10);

        store.put(d);

        assertThat(store.size()).isEqualTo(3);
        assertThat(store.get(a.target())).as("the oldest went").isEmpty();
        assertThat(store.get(d.target())).isPresent();
    }

    @Test
    void anItemExpiresAfterItsTimeToLiveUnlessItIsRefreshed() {
        MutableItem kept = item("k".getBytes(), "1", 1);
        MutableItem gone = item("g".getBytes(), "1", 1);
        store.put(kept);
        store.put(gone);
        now.addAndGet(60 * 60 * 1000L);
        store.put(kept);

        now.addAndGet(61 * 60 * 1000L);

        assertThat(store.get(gone.target())).isEmpty();
        assertThat(store.get(kept.target())).isPresent();
    }
}
