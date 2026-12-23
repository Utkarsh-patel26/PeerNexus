package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RoomCodesTest {

    private final AtomicLong now = new AtomicLong(1_000);
    private final RoomCodes codes = new RoomCodes(10, now::get);

    private int put(String id, String from) {
        return codes.handle("/code/put/" + id + "/" + RoomCodes.hash("proof") + "/" + RoomCodes.hash("stop")
                + "/c2VhbGVkLWludml0YXRpb24", from).status();
    }

    private RoomCodes.Result get(String id, String proof, String from) {
        return codes.handle("/code/get/" + id + "/" + proof, from);
    }

    @Test
    void theInvitationComesBackForTheRightProofUntilTheTimeIsUp() {
        assertThat(put("ABCD", "a")).isEqualTo(200);
        assertThat(get("ABCD", "proof", "b")).isEqualTo(new RoomCodes.Result(200, "c2VhbGVkLWludml0YXRpb24"));
        now.addAndGet(RoomCodes.TTL_MILLIS);
        assertThat(get("ABCD", "proof", "b").status()).isEqualTo(404);
        assertThat(put("ABCD", "a")).as("the letters are free again").isEqualTo(200);
    }

    @Test
    void lettersInUseAreRefusedAndNotReplaced() {
        put("ABCD", "a");
        assertThat(put("ABCD", "b")).isEqualTo(409);
    }

    @Test
    void wrongProofsLookLikeUnknownCodesAndEndTheCodeAfterAFew() {
        put("ABCD", "a");
        RoomCodes.Result unknown = get("ZZZZ", "proof", "b");
        for (int i = 0; i < RoomCodes.MAX_WRONG; i++) {
            assertThat(get("ABCD", "guess" + i, "guesser" + i)).isEqualTo(unknown);
        }
        assertThat(get("ABCD", "proof", "c")).isEqualTo(unknown);
    }

    @Test
    void onlyWhoMadeACodeEndsIt() {
        put("ABCD", "a");
        assertThat(codes.handle("/code/end/ABCD/proof", "b").status()).isEqualTo(404);
        assertThat(get("ABCD", "proof", "b").status()).isEqualTo(200);
        assertThat(codes.handle("/code/end/ABCD/stop", "b").status()).isEqualTo(200);
        assertThat(get("ABCD", "proof", "b").status()).isEqualTo(404);
    }

    @Test
    void triesAndCodesAreLimitedForEachAddress() {
        for (int i = 0; i < 20; i++) {
            get("ZZZZ", "x", "busy");
        }
        assertThat(get("ZZZZ", "x", "busy").status()).isEqualTo(429);
        assertThat(get("ZZZZ", "x", "other").status()).isEqualTo(404);
        for (int i = 0; i < 10; i++) {
            assertThat(put("AAA" + (char) ('A' + i), "busy")).isEqualTo(200);
        }
        assertThat(put("BBBB", "busy")).isEqualTo(429);
    }

    @Test
    void anythingElseIsRefused() {
        for (String path : new String[] {"/code/", "/code/put/ABCD", "/code/put/abcd/x/y/z", "/code/list/ABCD/x",
            "/code/put/ABCD/" + RoomCodes.hash("a") + "/" + RoomCodes.hash("b") + "/" + "A".repeat(4000)}) {
            assertThat(codes.handle(path, "a").status()).as(path).isEqualTo(400);
        }
    }
}
