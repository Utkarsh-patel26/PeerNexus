package com.example.jtorrent.noise;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * The official test vectors from cacophony ({@code vectors/cacophony.txt},
 * https://github.com/haskell-cryptography/cacophony) for Noise_IK_25519_ChaChaPoly_SHA256 and
 * Noise_XX_25519_ChaChaPoly_SHA256: fixed keys, the six messages (handshake then transport) byte for byte, and the
 * handshake hash.
 */
class NoiseVectorsTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final String PROLOGUE = "4a6f686e2047616c74";
    private static final String INIT_STATIC = "e61ef9919cde45dd5f82166404bd08e38bceb5dfdfded0a34c8df7ed542214d1";
    private static final String INIT_EPHEMERAL = "893e28b9dc6ca8d611ab664754b8ceb7bac5117349a4439a6b0569da977c464a";
    private static final String RESP_STATIC = "4a3acbfdb163dec651dfa3194dece676d437029c62a408b4c5ea9114246e4893";
    private static final String RESP_EPHEMERAL = "bbdb4cdbd309f1a1f2e1456967fe288cadd6f712d65dc7b7793d5e63da6b375b";
    private static final String[] PAYLOADS = {"4c756477696720766f6e204d69736573", "4d757272617920526f746862617264",
        "462e20412e20486179656b", "4361726c204d656e676572", "4a65616e2d426170746973746520536179",
        "457567656e2042f6686d20766f6e2042617765726b"};

    /** Run the vector's six messages, checking each byte for byte; returns the handshake hash in hex. */
    private static String run(HandshakeState.Pattern pattern, byte[] remoteStaticForInitiator, String[] ciphertexts)
            throws Exception {
        HandshakeState initiator = new HandshakeState(pattern, true, HEX.parseHex(PROLOGUE),
                X25519.fromPrivate(HEX.parseHex(INIT_STATIC)), remoteStaticForInitiator, HEX.parseHex(INIT_EPHEMERAL),
                new SecureRandom());
        HandshakeState responder = new HandshakeState(pattern, false, HEX.parseHex(PROLOGUE),
                X25519.fromPrivate(HEX.parseHex(RESP_STATIC)), null, HEX.parseHex(RESP_EPHEMERAL), new SecureRandom());
        CipherState[] initCiphers = null;
        CipherState[] respCiphers = null;
        for (int i = 0; i < PAYLOADS.length; i++) {
            boolean fromInitiator = i % 2 == 0;
            byte[] payload = HEX.parseHex(PAYLOADS[i]);
            byte[] sent;
            byte[] received;
            if (i < pattern.messageCount()) {
                HandshakeState writer = fromInitiator ? initiator : responder;
                HandshakeState reader = fromInitiator ? responder : initiator;
                sent = writer.writeMessage(payload);
                received = reader.readMessage(sent);
            } else {
                if (initCiphers == null) {
                    initCiphers = initiator.split();
                    respCiphers = responder.split();
                }
                CipherState[] writer = fromInitiator ? initCiphers : respCiphers;
                CipherState[] reader = fromInitiator ? respCiphers : initCiphers;
                sent = writer[0].encryptWithAd(new byte[0], payload);
                received = reader[1].decryptWithAd(new byte[0], sent);
            }
            assertThat(HEX.formatHex(sent)).as("message " + i).isEqualTo(ciphertexts[i]);
            assertThat(received).as("payload " + i).isEqualTo(payload);
        }
        assertThat(responder.handshakeHash()).isEqualTo(initiator.handshakeHash());
        return HEX.formatHex(initiator.handshakeHash());
    }

    @Test
    void ikMatchesTheOfficialVectorByteForByte() throws Exception {
        String hash = run(HandshakeState.Pattern.IK, HEX.parseHex("31e0303fd6418d2f8c0e78b91f22e8caed0fbe48656dcf4767e4834f701b8f62"),
                new String[] {
                    "ca35def5ae56cec33dc2036731ab14896bc4c75dbb07a61f879f8e3afa4c7944718da798efbcd91528520204f904b9bd"
                        + "6c7413dccdc214d951e15253e39987f18146e8cd0873654207148333479d4d16c289f0294b29960a72f48e0b7bba2"
                        + "e89083169825e59642148d492020664ccf7",
                    "95ebc60d2b1fa672c1f46a8aa265ef51bfe38e7ccb39ec5be34069f1448088435361e70b2ed446e6c9ec387d1d6b3b84"
                        + "0f194e373979d241b203c4acafccf5",
                    "050e9f3c8fac16b68dbce8f8c4bfbf6617c897f9ada4aa29aa19c8",
                    "344233a6cabb7141d80f3da2fedc311d9646bbb0f505afe403a667",
                    "62cdeeb172ad7ade7aa7d9e069da5790f12331bfa00177787a1d0810c67dc3b2b4",
                    "029bead1b40992327044d409d9a1f3ad8f36c3c452775d557e18bbeb2e8dfcead32d514024"});
        assertThat(hash).isEqualTo("0b0f68fb0c27e03ce9b97565995ed4838cc0581b762ef72b062f6a546419fad7");
    }

    @Test
    void xxMatchesTheOfficialVectorByteForByte() throws Exception {
        String hash = run(HandshakeState.Pattern.XX, null, new String[] {
            "ca35def5ae56cec33dc2036731ab14896bc4c75dbb07a61f879f8e3afa4c79444c756477696720766f6e204d69736573",
            "95ebc60d2b1fa672c1f46a8aa265ef51bfe38e7ccb39ec5be34069f14480884381cbad1f276e038c48378ffce2b65285e08d6b"
                + "68aaa3629a5a8639392490e5b9bd5269c2f1e4f488ed8831161f19b7815528f8982ffe09be9b5c412f8a0db50f8814c7194e"
                + "83f23dbd8d162c9326ad",
            "c7195ffacac1307ff99046f219750fc47693e23c3cb08b89c2af808b444850a80ae475b9df0f169ae80a89be0865b57f58c9fe"
                + "a0d4ec82a286427402f113e4b6ae769a1d95941d49b25030",
            "96763ed773f8e47bb3712f0e29b3060ffc956ffc146cee53d5e1df",
            "3e40f15f6f3a46ae446b253bf8b1d9ffb6ed9b174d272328ff91a7e2e5c79c07f5",
            "eb3f3515110702e047a6c9da4478b6ead94873c11c0f2d710ddb3f09fce024b3a58502ae3f"});
        assertThat(hash).isEqualTo("c8e5f64e846193be2a834104c2a009868d6c9f3bd3c186299888b488b2f1f58e");
    }

    @Test
    void theResponderStaticKeyOfTheVectorsIsTheOneTheIkInitiatorWasGiven() {
        assertThat(HEX.formatHex(X25519.fromPrivate(HEX.parseHex(RESP_STATIC)).publicKey()))
                .isEqualTo("31e0303fd6418d2f8c0e78b91f22e8caed0fbe48656dcf4767e4834f701b8f62");
    }
}
