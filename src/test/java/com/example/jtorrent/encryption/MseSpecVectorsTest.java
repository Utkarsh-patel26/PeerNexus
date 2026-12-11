package com.example.jtorrent.encryption;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * Known answers for the primitives of Message Stream Encryption. The RC4 vectors are RFC 6229 (key 0102030405). The
 * Diffie-Hellman, hash and key values were produced with an independent implementation (Python hashlib, pow() and the
 * cryptography package's ARC4) from the private keys 01..14 (initiator) and 65..78 (responder, hex) and the torrent
 * hash A0..B3, following the specification text.
 */
class MseSpecVectorsTest {

    private static final HexFormat HEX = HexFormat.of();

    private static final String YA = "96e112dab29e8c5272accb9b17b26887ce54a144a4e3b697c7d159b7a817e556b0918db2b4c658e02a87f7e5fb14b18a553e084cbf3dad2d30f16596ccb982d406258c61b30c5c1dae2ddc60bdbd48d79896312aad63238c39e1a633821eb693";
    private static final String YB = "d32ae8cedd0de9ca4fe67e35626bb8c7cdb0966727d899f6a62fdb2b68817f9ddc4b684e3eb34030b8dba4e028b7cff3264020340cb4eab61923cdc4e4216ba873368d83f0a38e497f1f6b4e3d2012eb91a3ee6056f966f9eae732089b6fa46e";
    private static final String SECRET = "d05ed96a95215a89b44073afe5d0b1626289ac01cff7849392948b2470b346547e944d7562a897ae86976bc389999083ec09572dbdc8ed7f6a0a86a1aa42a3ca04209b72d8239890360435640643b76479ed7836f1857963fcc7cb72084c3ab4";

    private static byte[] range(int from, int count) {
        byte[] bytes = new byte[count];
        for (int i = 0; i < count; i++) {
            bytes[i] = (byte) (from + i);
        }
        return bytes;
    }

    @Test
    void theGroupIsTheSpecifiedSafePrimeAndGeneratorTwo() {
        assertThat(MessageStreamEncryption.DH_P.bitLength()).isEqualTo(768);
        assertThat(MessageStreamEncryption.DH_P.toString(16).toUpperCase()).isEqualTo(
                "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74"
                        + "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437"
                        + "4FE1356D6D51C245E485B576625E7EC6F44C42E9A63A36210000000000090563");
        assertThat(MessageStreamEncryption.DH_G).isEqualTo(BigInteger.TWO);
        assertThat(MessageStreamEncryption.DH_P.isProbablePrime(50)).isTrue();
    }

    @Test
    void rc4MatchesRfc6229AtOffsetZero() {
        byte[] key = {1, 2, 3, 4, 5};

        byte[] stream = new MessageStreamEncryption.Rc4(key, 0).update(new byte[16]);

        assertThat(HEX.formatHex(stream)).isEqualTo("b2396305f03dc027ccc3524a0a1118a8");
    }

    @Test
    void theFirst1024BytesOfKeystreamAreDiscarded() {
        byte[] key = {1, 2, 3, 4, 5};

        byte[] stream = new MessageStreamEncryption.Rc4(key, MessageStreamEncryption.RC4_DISCARD).update(new byte[16]);

        assertThat(HEX.formatHex(stream)).as("RFC 6229, offset 1024").isEqualTo("30abbcc7c20b01609f23ee2d5f6bb7df");
        MessageStreamEncryption.Rc4 manual = new MessageStreamEncryption.Rc4(key, 0);
        manual.update(new byte[1024]);
        assertThat(manual.update(new byte[16])).isEqualTo(stream);
    }

    @Test
    void publicKeysAndTheSharedSecretMatchTheIndependentComputation() {
        MessageStreamEncryption a = new MessageStreamEncryption();
        MessageStreamEncryption b = new MessageStreamEncryption();
        a.generateKeyPair(range(1, 20));
        b.generateKeyPair(range(101, 20));

        assertThat(HEX.formatHex(a.getPublicKey())).isEqualTo(YA);
        assertThat(HEX.formatHex(b.getPublicKey())).isEqualTo(YB);
        a.computeSecret(b.getPublicKey());
        b.computeSecret(a.getPublicKey());
        assertThat(HEX.formatHex(a.getSecret())).isEqualTo(SECRET);
        assertThat(b.getSecret()).isEqualTo(a.getSecret());
    }

    @Test
    void theRequestHashesAndKeysMatchTheIndependentComputation() {
        byte[] secret = HEX.parseHex(SECRET);
        byte[] skey = range(0xA0, 20);

        assertThat(HEX.formatHex(MessageStreamEncryption.hash("req1", secret)))
                .isEqualTo("78fffb0f23055a793ff7609f359e04e383ec3505");
        byte[] req2 = MessageStreamEncryption.hash("req2", skey);
        byte[] req3 = MessageStreamEncryption.hash("req3", secret);
        byte[] masked = new byte[20];
        for (int i = 0; i < 20; i++) {
            masked[i] = (byte) (req2[i] ^ req3[i]);
        }
        assertThat(HEX.formatHex(masked)).isEqualTo("fcfad34890e94b632f779bca5563d5b46411aacf");
        assertThat(HEX.formatHex(MessageStreamEncryption.hash("keyA", secret, skey)))
                .isEqualTo("8887f5fcbc545840efb2dc646e7af6bbaae8859d");
        assertThat(HEX.formatHex(MessageStreamEncryption.hash("keyB", secret, skey)))
                .isEqualTo("70c7d9f528ca64bdd3d2c7c0b232c9b035abf669");
    }

    @Test
    void initiatorAndResponderUseOppositeKeysForTheTwoDirections() {
        byte[] skey = range(0xA0, 20);
        MessageStreamEncryption initiator = new MessageStreamEncryption();
        MessageStreamEncryption responder = new MessageStreamEncryption();
        initiator.generateKeyPair(range(1, 20));
        responder.generateKeyPair(range(101, 20));
        initiator.computeSecret(responder.getPublicKey());
        responder.computeSecret(initiator.getPublicKey());
        initiator.initializeCiphers(skey, true);
        responder.initializeCiphers(skey, false);

        // what the initiator sends is the keyA stream after 1024 bytes; the responder sends keyB's
        assertThat(HEX.formatHex(initiator.encrypt(new byte[16]))).isEqualTo("c74e6fbf252338a9c484c3dd4f8f2d3b");
        assertThat(HEX.formatHex(responder.encrypt(new byte[16]))).isEqualTo("eba8d61108ceeec0cca828d1e71a07b2");
    }

    @Test
    void publicKeysThatAreNotGroupElementsAreRefused() {
        MessageStreamEncryption dh = new MessageStreamEncryption();
        dh.generateKeyPair(range(1, 20));
        byte[] one = new byte[96];
        one[95] = 1;

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> dh.computeSecret(new byte[96]))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> dh.computeSecret(one))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> dh.computeSecret(
                MessageStreamEncryption.DH_P.subtract(BigInteger.ONE).toByteArray()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
