package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoomCodecTest {

    @TempDir
    Path tempDir;

    private NodeIdentity alice;
    private NodeIdentity mallory;
    private final byte[] roomId = new byte[16];
    private final byte[] key = new byte[32];

    @BeforeEach
    void identities() throws Exception {
        alice = new IdentityStore(tempDir.resolve("a")).loadOrCreate();
        mallory = new IdentityStore(tempDir.resolve("m")).loadOrCreate();
        Arrays.fill(roomId, (byte) 5);
        Arrays.fill(key, (byte) 9);
    }

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void aSealedMessageOpensToWhatWasSentAndWhoSentIt() {
        RoomCodec codec = new RoomCodec(roomId, key);

        RoomCodec.Opened opened = codec.open(codec.seal(alice, 77, 64, text("hi")));

        assertThat(opened).isNotNull();
        assertThat(opened.sender()).isEqualTo(alice.nodeId());
        assertThat(opened.counter()).isEqualTo(77);
        assertThat(opened.type()).isEqualTo(64);
        assertThat(opened.body()).isEqualTo(text("hi"));
    }

    @Test
    void theTextIsNotInTheSealedBytes() {
        RoomCodec codec = new RoomCodec(roomId, key);

        byte[] sealed = codec.seal(alice, 1, 64, text("a secret plan"));

        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("secret");
    }

    @Test
    void anotherKeyOrAnotherRoomCannotOpenIt() {
        byte[] sealed = new RoomCodec(roomId, key).seal(alice, 1, 64, text("hi"));
        byte[] otherKey = key.clone();
        otherKey[3] ^= 1;
        byte[] otherRoom = roomId.clone();
        otherRoom[3] ^= 1;

        assertThat(new RoomCodec(roomId, otherKey).open(sealed)).isNull();
        assertThat(new RoomCodec(otherRoom, key).open(sealed)).isNull();
    }

    @Test
    void changingAnyByteMakesItUnreadable() {
        RoomCodec codec = new RoomCodec(roomId, key);
        byte[] sealed = codec.seal(alice, 1, 64, text("hi there"));

        for (int i = 0; i < sealed.length; i++) {
            byte[] changed = sealed.clone();
            changed[i] ^= 1;
            assertThat(codec.open(changed)).as("byte " + i).isNull();
        }
        assertThat(codec.open(Arrays.copyOf(sealed, sealed.length - 1))).isNull();
        assertThat(codec.open(new byte[0])).isNull();
        assertThat(codec.open(new byte[RoomCodec.OVERHEAD - 1])).isNull();
    }

    @Test
    void aMemberWhoKnowsTheKeyCannotWriteInAnotherMembersName() {
        RoomCodec codec = new RoomCodec(roomId, key);
        byte[] fromMallory = codec.seal(mallory, 5, 64, text("pay me"));
        byte[] forged = fromMallory.clone();
        System.arraycopy(alice.nodeId(), 0, forged, 0, 32); // Mallory puts Alice's NodeId on her own message

        assertThat(codec.open(fromMallory)).isNotNull();
        assertThat(codec.open(forged)).isNull();
    }
}
