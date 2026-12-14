package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PrivateCipherTest {

    private static final int CHUNK = PrivateCipher.CHUNK;
    private final byte[] key = PrivateShareFiles.newKey();

    private static byte[] data(int length, long seed) {
        byte[] bytes = new byte[length];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private byte[] encrypt(int file, byte[] plain) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrivateCipher.encrypt(key, file, new ByteArrayInputStream(plain), out);
        return out.toByteArray();
    }

    private byte[] decrypt(byte[] key, int file, byte[] cipher) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrivateCipher.decrypt(key, file, new ByteArrayInputStream(cipher), out);
        return out.toByteArray();
    }

    @Test
    void everySizeAroundTheChunkBoundariesRoundTripsAndHasTheAnnouncedLength() throws Exception {
        for (int length : new int[] {0, 1, 15, CHUNK - 1, CHUNK, CHUNK + 1, 2 * CHUNK, 3 * CHUNK + 5}) {
            byte[] plain = data(length, length);

            byte[] cipher = encrypt(1, plain);

            assertThat(cipher).as("length %d", length).hasSize((int) PrivateCipher.encryptedLength(length));
            assertThat(decrypt(key, 1, cipher)).as("length %d", length).isEqualTo(plain);
        }
    }

    @Test
    void theCiphertextHoldsNoRunOfThePlaintext() throws Exception {
        byte[] plain = new byte[3 * CHUNK];
        Arrays.fill(plain, (byte) 'A');

        byte[] cipher = encrypt(1, plain);

        String text = new String(cipher, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(text).doesNotContain("A".repeat(16));
    }

    @Test
    void theSameContentInTwoFilesOrTwoChunksEncryptsDifferently() throws Exception {
        byte[] plain = new byte[2 * CHUNK];

        byte[] first = encrypt(1, plain);
        byte[] second = encrypt(2, plain);

        assertThat(Arrays.copyOfRange(first, 0, 64)).isNotEqualTo(Arrays.copyOfRange(second, 0, 64));
        assertThat(Arrays.copyOfRange(first, 0, 64)).as("chunk 0 against chunk 1 of the same file")
                .isNotEqualTo(Arrays.copyOfRange(first, CHUNK + 16, CHUNK + 16 + 64));
    }

    @Test
    void aWrongKeyIsRefusedWithAClearErrorAndNoOutput() throws Exception {
        byte[] cipher = encrypt(1, data(1000, 1));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        assertThatThrownBy(() -> PrivateCipher.decrypt(PrivateShareFiles.newKey(), 1,
                new ByteArrayInputStream(cipher), out)).isInstanceOf(PrivateCipher.AuthenticationException.class)
                .hasMessageContaining("key is wrong");
        assertThat(out.size()).as("nothing is released before the check passes").isZero();
    }

    @Test
    void aFlippedByteInAnyChunkIsDetected() throws Exception {
        byte[] cipher = encrypt(1, data(3 * CHUNK + 10, 2));
        for (int at : new int[] {0, CHUNK / 2, CHUNK + 16 + 5, cipher.length - 1}) {
            byte[] tampered = cipher.clone();
            tampered[at] ^= 1;

            assertThatThrownBy(() -> decrypt(key, 1, tampered)).as("byte %d", at)
                    .isInstanceOf(PrivateCipher.AuthenticationException.class);
        }
    }

    @Test
    void cuttingTheEndOffAtAChunkBoundaryOrMidChunkIsDetected() throws Exception {
        byte[] cipher = encrypt(1, data(3 * CHUNK, 3));
        int chunk = CHUNK + PrivateCipher.TAG;

        assertThatThrownBy(() -> decrypt(key, 1, Arrays.copyOf(cipher, 2 * chunk)))
                .as("whole last chunk missing").isInstanceOf(PrivateCipher.AuthenticationException.class);
        assertThatThrownBy(() -> decrypt(key, 1, Arrays.copyOf(cipher, cipher.length - 7)))
                .as("cut mid chunk").isInstanceOf(PrivateCipher.AuthenticationException.class);
        assertThatThrownBy(() -> decrypt(key, 1, new byte[3])).as("shorter than a tag")
                .isInstanceOf(PrivateCipher.AuthenticationException.class);
    }

    @Test
    void reorderedAndAddedChunksAreDetected() throws Exception {
        byte[] cipher = encrypt(1, data(3 * CHUNK, 4));
        int chunk = CHUNK + PrivateCipher.TAG;
        byte[] swapped = cipher.clone();
        System.arraycopy(cipher, 0, swapped, chunk, chunk);
        System.arraycopy(cipher, chunk, swapped, 0, chunk);
        byte[] extended = Arrays.copyOf(cipher, cipher.length + chunk);
        System.arraycopy(cipher, 0, extended, cipher.length, chunk);

        assertThatThrownBy(() -> decrypt(key, 1, swapped)).isInstanceOf(PrivateCipher.AuthenticationException.class);
        assertThatThrownBy(() -> decrypt(key, 1, extended)).isInstanceOf(PrivateCipher.AuthenticationException.class);
    }

    @Test
    void aFileEncryptedAsOneNumberDoesNotDecryptAsAnother() throws Exception {
        byte[] cipher = encrypt(1, data(100, 5));

        assertThatThrownBy(() -> decrypt(key, 2, cipher)).isInstanceOf(PrivateCipher.AuthenticationException.class);
    }

    @Test
    void aKeyThatIsNotThirtyTwoBytesIsRefused() {
        assertThatThrownBy(() -> PrivateCipher.encrypt(new byte[16], 1, new ByteArrayInputStream(new byte[1]),
                new ByteArrayOutputStream())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PrivateCipher.decrypt(null, 1, new ByteArrayInputStream(new byte[20]),
                new ByteArrayOutputStream())).isInstanceOf(IllegalArgumentException.class);
    }
}
