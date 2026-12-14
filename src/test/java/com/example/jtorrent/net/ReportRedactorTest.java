package com.example.jtorrent.net;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReportRedactorTest {

    private static String redact(String text) {
        return ReportRedactor.redact(text, "C:\\Users\\alice");
    }

    @Test
    void shareLinksAndTheirKeysAreRemovedInEveryForm() {
        String text = "got peernexus://s/ABCDEFGHIJKLMNOPQRSTUVWXYZ?n=1&k=SECRETKEYSECRETKEY&dn=x and "
                + "https://relay.example.org/s/ABCDEFGHIJKLMNOPQRSTUVWXYZ23?k=SECRET2 and magnet:?xt=urn:btih:abc&x.pe=1.2.3.4:5";

        String out = redact(text);

        assertThat(out).doesNotContain("SECRET").doesNotContain("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
                .doesNotContain("magnet:?xt").contains("<share link removed>");
    }

    @Test
    void aKeyParameterOutsideAKnownLinkIsStillRemoved() {
        assertThat(redact("GET /thing?a=1&k=TOPSECRET&b=2")).doesNotContain("TOPSECRET").contains("k=<removed>");
    }

    @Test
    void secretsInSettingsAndUrlsAreRemoved() {
        String out = redact("{\"webPassword\": \"hunter2\", \"tlsKeystorePassword\":\"abc\", \"relays\": "
                + "[\"https://user:pw123@relay.example.org\"]} password=letmein");

        assertThat(out).doesNotContain("hunter2").doesNotContain("abc\"").doesNotContain("pw123")
                .doesNotContain("letmein").contains("relay.example.org");
    }

    @Test
    void theEndOfAnAddressGoesButTheNetworkAndThePortStayToShowWhichKindItWas() {
        String out = redact("seen at 203.0.113.77:6881, local 192.168.1.20, v6 2001:db8:1234:5678:aaaa:bbbb:cccc:dddd");

        assertThat(out).contains("203.0.113.x:6881").contains("192.168.1.x").contains("2001:db8:1234:5678:x")
                .doesNotContain("203.0.113.77").doesNotContain("192.168.1.20").doesNotContain("aaaa:bbbb");
    }

    @Test
    void aNodeIdIsShortenedAndTheHomeFolderHidden() {
        String id = "0123456789abcdef".repeat(4);

        String out = redact("node " + id + " saved in C:\\Users\\alice\\AppData\\state and C:/Users/alice/x");

        assertThat(out).contains("01234567...").doesNotContain(id).doesNotContain("alice")
                .contains("~\\AppData\\state").contains("~/x");
    }

    @Test
    void anOrdinaryLineIsLeftAsItWas() {
        String line = "2026-12-14 02:00:51 [INFO ] Connected to the sender via relay after 12 s (piece 4 of 90)";

        assertThat(redact(line)).isEqualTo(line);
        assertThat(ReportRedactor.redact(null, null)).isEmpty();
    }
}
