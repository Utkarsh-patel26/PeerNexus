package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class MutableItemTest {

    private static final HexFormat HEX = HexFormat.of();
    /** The test vectors of BEP 44. */
    private static final byte[] BEP_KEY = HEX.parseHex("77ff84905a91936367c01360803104f92432fcd904a43511876df5cdf3e7e548");
    private static final byte[] HELLO = "Hello World!".getBytes(StandardCharsets.US_ASCII);

    @TempDir
    Path tempDir;

    @Test
    void theTargetIsTheSha1OfTheKeyFollowedByTheSalt() {
        MutableItem plain = new MutableItem(BEP_KEY, new byte[0], HELLO, 1, new byte[64]);
        MutableItem salted = new MutableItem(BEP_KEY, "foobar".getBytes(StandardCharsets.US_ASCII), HELLO, 1,
                new byte[64]);

        assertThat(HEX.formatHex(plain.target())).isEqualTo("4a533d47ec9c7d95b1ad75f576cffc641853b750");
        assertThat(HEX.formatHex(salted.target())).isEqualTo("411eba73b6f087ca51a3795d9c8c938d365e32c1");
    }

    @Test
    void theSignedBytesAreTheOnesBep44Describes() {
        byte[] bytes = MutableItem.signingBytes("foobar".getBytes(StandardCharsets.US_ASCII), 1, HELLO);
        byte[] withoutSalt = MutableItem.signingBytes(new byte[0], 1, HELLO);

        assertThat(new String(bytes, StandardCharsets.US_ASCII)).isEqualTo("4:salt6:foobar3:seqi1e1:v12:Hello World!");
        assertThat(new String(withoutSalt, StandardCharsets.US_ASCII)).isEqualTo("3:seqi1e1:v12:Hello World!");
    }

    @Test
    void theSignaturesOfBep44VerifyAndNothingElseDoes() {
        byte[] noSalt = HEX.parseHex("305ac8aeb6c9c151fa120f120ea2cfb923564e11552d06a5d856091e5e853cff"
                + "1260d3f39e4999684aa92eb73ffd136e6f4f3ecbfda0ce53a1608ecd7ae21f01");
        byte[] salted = HEX.parseHex("6834284b6b24c3204eb2fea824d82f88883a3d95e8b4a21b8c0ded553d17d17d"
                + "df9a8a7104b1258f30bed3787e6cb896fca78c58f8e03b5f18f14951a87d9a08");

        assertThat(new MutableItem(BEP_KEY, new byte[0], HELLO, 1, noSalt).verify()).isTrue();
        assertThat(new MutableItem(BEP_KEY, "foobar".getBytes(StandardCharsets.US_ASCII), HELLO, 1, salted).verify())
                .isTrue();
        assertThat(new MutableItem(BEP_KEY, new byte[0], HELLO, 2, noSalt).verify()).as("another seq").isFalse();
        assertThat(new MutableItem(BEP_KEY, new byte[0], "Hello World?".getBytes(StandardCharsets.US_ASCII), 1, noSalt)
                .verify()).as("another value").isFalse();
        assertThat(new MutableItem(BEP_KEY, "foobar".getBytes(StandardCharsets.US_ASCII), HELLO, 1, noSalt).verify())
                .as("a signature made without the salt").isFalse();
    }

    @Test
    void anItemSignedByAnIdentityVerifiesAndAnyChangeBreaksIt() throws Exception {
        NodeIdentity identity = new IdentityStore(tempDir).loadOrCreate();
        byte[] salt = "pnx".getBytes(StandardCharsets.US_ASCII);

        MutableItem item = MutableItem.sign(identity, salt, HELLO, 7);

        assertThat(item.key()).isEqualTo(identity.nodeId());
        assertThat(item.verify()).isTrue();
        assertThat(new MutableItem(item.key(), item.salt(), item.value(), 8, item.signature()).verify()).isFalse();
        byte[] other = HELLO.clone();
        other[0] ^= 1;
        assertThat(new MutableItem(item.key(), item.salt(), other, 7, item.signature()).verify()).isFalse();
        byte[] flipped = item.signature().clone();
        flipped[10] ^= 1;
        assertThat(new MutableItem(item.key(), item.salt(), item.value(), 7, flipped).verify()).isFalse();
    }

    @Test
    void aMalformedItemNeverVerifiesAndNeverThrows() {
        assertThat(new MutableItem(new byte[5], new byte[0], HELLO, 1, new byte[64]).verify()).isFalse();
        assertThat(new MutableItem(BEP_KEY, new byte[0], HELLO, 1, new byte[3]).verify()).isFalse();
        assertThat(new MutableItem(BEP_KEY, new byte[0], HELLO, -1, new byte[64]).verify()).isFalse();
    }
}
