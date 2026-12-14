package com.example.jtorrent.noise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Noise static key belongs to the NodeId: anyone can compute its public half from the NodeId alone. */
class NoiseKeysTest {

    @TempDir
    Path tempDir;

    @Test
    void thePublicKeyComputedFromTheNodeIdIsTheOneOfThePrivateKeyOnlyTheNodeHas() throws Exception {
        for (int i = 0; i < 6; i++) {
            NodeIdentity identity = new IdentityStore(tempDir.resolve("n" + i)).loadOrCreate();

            byte[] fromSecret = X25519.fromPrivate(identity.noiseStaticPrivate()).publicKey();

            assertThat(NodeIdentity.noiseStaticPublic(identity.nodeId())).isEqualTo(fromSecret);
        }
    }

    @Test
    void theKeySurvivesReloadingTheIdentity() throws Exception {
        NodeIdentity first = new IdentityStore(tempDir.resolve("same")).loadOrCreate();
        NodeIdentity again = new IdentityStore(tempDir.resolve("same")).loadOrCreate();

        assertThat(again.noiseStaticPrivate()).isEqualTo(first.noiseStaticPrivate());
    }

    @Test
    void aNodeIdThatIsNotACurvePointEncodingIsRefused() {
        byte[] one = new byte[32];
        one[0] = 1; // y = 1: the identity point, no Montgomery u exists
        byte[] notCanonical = new byte[32];
        java.util.Arrays.fill(notCanonical, (byte) 0xff);
        notCanonical[31] = 0x7f; // y = 2^255 - 1 is not below p

        assertThatThrownBy(() -> NodeIdentity.noiseStaticPublic(one)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NodeIdentity.noiseStaticPublic(notCanonical))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NodeIdentity.noiseStaticPublic(new byte[31]))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
