package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PrivateRangeReaderTest {

    private static final byte[] KEY = new byte[32];

    static {
        Arrays.fill(KEY, (byte) 9);
    }

    private final List<long[]> reads = new ArrayList<>();

    private static byte[] plain(int length) {
        byte[] bytes = new byte[length];
        new Random(5).nextBytes(bytes);
        return bytes;
    }

    private static byte[] encrypt(byte[] plain) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrivateCipher.encrypt(KEY, 1, new ByteArrayInputStream(plain), out);
        return out.toByteArray();
    }

    private PrivateRangeReader reader(byte[] stored, long plainLength) {
        return new PrivateRangeReader(KEY, 1, plainLength, (offset, length) -> {
            reads.add(new long[] {offset, length});
            return Arrays.copyOfRange(stored, (int) offset, (int) offset + length);
        });
    }

    @Test
    void anyRangeOfThePlaintextComesBackAndOnlyTheChunksThatHoldItAreRead() throws Exception {
        byte[] plain = plain(PrivateCipher.CHUNK * 3 + 12_345);
        PrivateRangeReader reader = reader(encrypt(plain), plain.length);

        assertThat(reader.read(0, 100)).isEqualTo(Arrays.copyOfRange(plain, 0, 100));
        assertThat(reads).as("the first chunk only").hasSize(1);
        reads.clear();

        int from = PrivateCipher.CHUNK * 2 - 10;
        assertThat(reader.read(from, 50)).as("across a chunk boundary").isEqualTo(Arrays.copyOfRange(plain, from, from + 50));
        assertThat(reads).extracting(r -> r[0]).containsExactly((long) (PrivateCipher.CHUNK + 16) * 1,
                (long) (PrivateCipher.CHUNK + 16) * 2);

        int tail = plain.length - 20;
        assertThat(reader.read(tail, 1_000)).as("the end is clamped").isEqualTo(Arrays.copyOfRange(plain, tail, plain.length));
        assertThat(reader.read(plain.length, 10)).isEmpty();
        assertThat(reader.read(plain.length + 99, 10)).isEmpty();
    }

    @Test
    void severalSmallReadsInsideOneChunkFetchThatChunkOnce() throws Exception {
        byte[] plain = plain(PrivateCipher.CHUNK * 2);
        PrivateRangeReader reader = reader(encrypt(plain), plain.length);

        reader.read(0, 100);
        reader.read(5_000, 100);
        reader.read(40_000, 100);

        assertThat(reads).as("a player reads small ranges one after the other").hasSize(1);
    }

    @Test
    void aFileThatEndsExactlyOnAChunkBoundaryAndAnEmptyFileAreRead() throws Exception {
        byte[] exact = plain(PrivateCipher.CHUNK * 2);
        assertThat(reader(encrypt(exact), exact.length).read(0, exact.length)).isEqualTo(exact);
        byte[] empty = new byte[0];
        assertThat(reader(encrypt(empty), 0).read(0, 10)).isEmpty();
    }

    @Test
    void aChunkThatWasChangedIsRefusedAndTheErrorNamesTheChunk() throws Exception {
        byte[] plain = plain(PrivateCipher.CHUNK * 3);
        byte[] stored = encrypt(plain);
        stored[(PrivateCipher.CHUNK + 16) + 500] ^= 1; // a byte inside chunk 1
        PrivateRangeReader reader = reader(stored, plain.length);

        assertThat(reader.read(0, 10)).as("chunk 0 is fine").isEqualTo(Arrays.copyOfRange(plain, 0, 10));
        assertThatThrownBy(() -> reader.read(PrivateCipher.CHUNK + 5, 10))
                .isInstanceOfSatisfying(PrivateCipher.AuthenticationException.class, e -> assertThat(e.chunk()).isEqualTo(1));
    }

    @Test
    void aChunkTakenFromAnotherPlaceInTheFileIsRefused() throws Exception {
        byte[] plain = plain(PrivateCipher.CHUNK * 3);
        byte[] stored = encrypt(plain);
        int size = PrivateCipher.CHUNK + 16;
        byte[] swapped = stored.clone();
        System.arraycopy(stored, 0, swapped, size, size); // chunk 0 stored where chunk 1 belongs
        PrivateRangeReader reader = reader(swapped, plain.length);

        assertThatThrownBy(() -> reader.read(size, 10)).isInstanceOf(PrivateCipher.AuthenticationException.class);
    }
}
