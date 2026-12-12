package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.util.Base32;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ShareLinkTest {

    private static final byte[] HASH = bytes(20, 1);
    private static final byte[] NODE = bytes(32, 100);
    private static final byte[] KEY = bytes(32, 200);
    private static final String HASH32 = Base32.encode(HASH);
    private static final String NODE32 = Base32.encode(NODE);

    @TempDir
    Path dir;

    private static byte[] bytes(int length, int start) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) (start + i);
        }
        return data;
    }

    private static ShareLink full() {
        return ShareLink.of(HASH, NODE,
                List.of(URI.create("https://relay.example.com"), URI.create("https://backup.example.org:8443")),
                List.of("203.0.113.5:6881", "[2001:db8::1]:6881", "192.168.1.20:51413"),
                "Holiday photos & videos (final) #2", 21_474_836_480L, null);
    }

    @Test
    void thePeerNexusLinkHasExactlyTheDocumentedShape() {
        String link = full().toPeerNexusUri();

        assertThat(link).isEqualTo("peernexus://s/" + HASH32 + "?n=" + NODE32
                + "&r=https%3A%2F%2Frelay.example.com&r=https%3A%2F%2Fbackup.example.org%3A8443"
                + "&a=203.0.113.5%3A6881&a=%5B2001%3Adb8%3A%3A1%5D%3A6881&a=192.168.1.20%3A51413"
                + "&dn=Holiday%20photos%20%26%20videos%20%28final%29%20%232&xl=21474836480");
    }

    @Test
    void everyFormRoundTrips() {
        ShareLink original = full();

        for (String text : List.of(original.toPeerNexusUri(),
                original.toHttpsUri(URI.create("https://relay.example.com")))) {
            ShareLink parsed = ShareLink.parse(text);
            assertThat(parsed.infoHash()).isEqualTo(HASH);
            assertThat(parsed.infoHashHex()).hasSize(40);
            assertThat(parsed.nodeId()).isEqualTo(NODE);
            assertThat(parsed.relays()).containsExactlyElementsOf(original.relays());
            assertThat(parsed.addresses()).containsExactlyElementsOf(original.addresses());
            assertThat(parsed.name()).isEqualTo("Holiday photos & videos (final) #2");
            assertThat(parsed.size()).isEqualTo(21_474_836_480L);
            assertThat(parsed.contentKey()).isNull();
            assertThat(parsed.toPeerNexusUri()).isEqualTo(original.toPeerNexusUri());
        }
    }

    @Test
    void theHttpsFormIsTheSamePayloadOnTheRelaysHost() {
        String https = full().toHttpsUri(URI.create("https://relay.example.com/"));

        assertThat(https).startsWith("https://relay.example.com/s/" + HASH32 + "?n=" + NODE32);
        assertThat(https.substring(https.indexOf('?'))).isEqualTo(
                full().toPeerNexusUri().substring(full().toPeerNexusUri().indexOf('?')));
        assertThatThrownBy(() -> full().toHttpsUri(URI.create("ftp://relay.example.com")))
                .isInstanceOf(ShareLinkException.class);
    }

    @Test
    void namesWithSpecialCharactersSurviveEveryForm() {
        for (String name : List.of("a&b=c", "100% sure #1?", "ünï 日本語 😀.mkv", "plus+sign and space", "x".repeat(255),
                "line break", "quote\"'<>", "back\\slash/slash", "..", "%41")) {
            ShareLink link = ShareLink.of(HASH, NODE, List.of(), List.of(), name, 5, null);
            assertThat(ShareLink.parse(link.toPeerNexusUri()).name()).as(name).isEqualTo(name);
            assertThat(ShareLink.parse(link.toHttpsUri(URI.create("https://r.example.com"))).name()).isEqualTo(name);
        }
    }

    @Test
    void aPrivateLinkCarriesItsKeyAndHasNoMagnetForm() {
        ShareLink link = ShareLink.of(HASH, NODE, List.of(URI.create("https://relay.example.com")), List.of(), "secret",
                10, KEY);

        String text = link.toPeerNexusUri();

        assertThat(text).endsWith("&k=" + Base32.encode(KEY));
        assertThat(ShareLink.parse(text).contentKey()).isEqualTo(KEY);
        assertThatThrownBy(link::toMagnetUri).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("private");
    }

    @Test
    void theMagnetFormIsForOtherClientsAndKeepsOnlyWhatTheyUnderstand() {
        String magnet = full().toMagnetUri();

        assertThat(magnet).startsWith("magnet:?xt=urn:btih:" + bytesToHex(HASH))
                .contains("&dn=Holiday%20photos%20%26%20videos%20%28final%29%20%232").contains("&xl=21474836480")
                .contains("&x.pe=203.0.113.5%3A6881").contains("&x.pe=%5B2001%3Adb8%3A%3A1%5D%3A6881")
                .doesNotContain("peernexus").doesNotContain("relay.example.com").doesNotContain(NODE32);
        ShareLink parsed = ShareLink.parse(magnet);
        assertThat(parsed.infoHash()).isEqualTo(HASH);
        assertThat(parsed.nodeId()).isNull();
        assertThat(parsed.relays()).isEmpty();
        assertThat(parsed.addresses()).containsExactlyElementsOf(full().addresses());
        assertThat(parsed.name()).isEqualTo("Holiday photos & videos (final) #2");
        assertThat(parsed.size()).isEqualTo(21_474_836_480L);
    }

    @Test
    void aMagnetFromAnotherClientParsesWithPlusAsSpaceAndBase32Hashes() {
        ShareLink parsed = ShareLink.parse("magnet:?xt=urn:btih:" + HASH32.toUpperCase() + "&dn=My+Movie&tr=udp%3A%2F%2Ft"
                + "&xl=12");

        assertThat(parsed.infoHash()).isEqualTo(HASH);
        assertThat(parsed.name()).isEqualTo("My Movie");
        assertThat(parsed.size()).isEqualTo(12);
    }

    @Test
    void surroundingWhitespaceFromPastingIsIgnoredAndTheSchemeIsCaseInsensitive() {
        String link = full().toPeerNexusUri();

        assertThat(ShareLink.parse("  \n" + link + "\r\n ").infoHash()).isEqualTo(HASH);
        assertThat(ShareLink.parse("PeerNexus://S/" + HASH32.toUpperCase() + link.substring(link.indexOf('?')))
                .infoHash()).isEqualTo(HASH);
    }

    @Test
    void unknownParametersAreIgnoredSoOlderClientsReadNewerLinks() {
        String link = full().toPeerNexusUri() + "&future=1&also=%E2%9C%93";

        assertThat(ShareLink.parse(link).name()).isEqualTo("Holiday photos & videos (final) #2");
    }

    @Test
    void aLinkMadeFromAShareNamesTheShareTheNodeAndTheRelays() throws Exception {
        NodeIdentity identity = new IdentityStore(dir).loadOrCreate();
        Share share = new Share("0102030405060708090a0b0c0d0e0f1011121314", dir.resolve("My Folder"), dir.resolve("x.torrent"),
                1234, List.of(), ShareStatus.SHARING);

        ShareLink link = ShareLink.forShare(share, identity, List.of(URI.create("https://relay.example.com")),
                List.of("203.0.113.5:6881"));

        assertThat(link.infoHashHex()).isEqualTo(share.infoHash());
        assertThat(link.nodeId()).isEqualTo(identity.nodeId());
        assertThat(link.name()).isEqualTo("My Folder");
        assertThat(link.size()).isEqualTo(1234);
        assertThat(ShareLink.parse(link.toPeerNexusUri()).nodeId()).isEqualTo(identity.nodeId());
    }

    static Stream<Arguments> hostileLinks() {
        String base = "peernexus://s/" + HASH32 + "?n=" + NODE32;
        List<Arguments> cases = new ArrayList<>();
        cases.add(Arguments.of("", "empty"));
        cases.add(Arguments.of("hello", "not a share link"));
        cases.add(Arguments.of("http://example.com/s/" + HASH32 + "?n=" + NODE32, "not a share link"));
        cases.add(Arguments.of("peernexus://x/" + HASH32 + "?n=" + NODE32, "not a share link"));
        cases.add(Arguments.of("peernexus://s/" + HASH32.substring(1) + "?n=" + NODE32, "info hash"));
        cases.add(Arguments.of("peernexus://s/" + HASH32.replace('a', '1') + "x?n=" + NODE32, "info hash"));
        cases.add(Arguments.of("peernexus://s/" + "!".repeat(32) + "?n=" + NODE32, "info hash"));
        cases.add(Arguments.of("peernexus://s/" + HASH32, "NodeId"));
        cases.add(Arguments.of(base.replace(NODE32, NODE32.substring(2)), "NodeId"));
        cases.add(Arguments.of(base + "&n=" + NODE32, "more than once"));
        cases.add(Arguments.of(base + "&dn=a&dn=b", "more than once"));
        cases.add(Arguments.of(base + "&xl=1&xl=2", "more than once"));
        cases.add(Arguments.of(base + "&xl=abc", "size"));
        cases.add(Arguments.of(base + "&xl=-5", "size"));
        cases.add(Arguments.of(base + "&xl=99999999999999999999", "size"));
        cases.add(Arguments.of(base + "&xl=" + (1L << 60), "size"));
        cases.add(Arguments.of(base + "&dn=bad%00char", "name"));
        cases.add(Arguments.of(base + "&dn=bad%0Achar", "name"));
        cases.add(Arguments.of(base + "&dn=" + "a".repeat(256), "name"));
        cases.add(Arguments.of(base + "&dn=%ff%fe", "percent"));
        cases.add(Arguments.of(base + "&dn=%zz", "percent"));
        cases.add(Arguments.of(base + "&dn=abc%4", "percent"));
        cases.add(Arguments.of(base + "&k=short", "key"));
        for (String scheme : List.of("ftp", "file", "javascript", "ws", "wss", "tcp", "data")) {
            cases.add(Arguments.of(base + "&r=" + scheme + "%3A%2F%2Frelay.example.com", "relay"));
        }
        cases.add(Arguments.of(base + "&r=https%3A%2F%2Fuser%3Apw%40relay.example.com", "relay"));
        cases.add(Arguments.of(base + "&r=https%3A%2F%2F", "relay"));
        cases.add(Arguments.of(base + "&r=relay.example.com", "relay"));
        cases.add(Arguments.of(base + "&r=https%3A%2F%2Frelay.example.com%2F%23frag", "relay"));
        cases.add(Arguments.of(base + "&r=https%3A%2F%2F" + "a".repeat(300) + ".com", "relay"));
        StringBuilder five = new StringBuilder(base);
        for (int i = 0; i < 5; i++) {
            five.append("&r=https%3A%2F%2Frelay").append(i).append(".example.com");
        }
        cases.add(Arguments.of(five.toString(), "relays"));
        StringBuilder many = new StringBuilder(base);
        for (int i = 0; i < 17; i++) {
            many.append("&a=10.0.0.").append(i + 1).append("%3A6881");
        }
        cases.add(Arguments.of(many.toString(), "addresses"));
        for (String address : List.of("evil.example.com%3A80", "10.0.0.1", "10.0.0.1%3A0", "10.0.0.1%3A70000",
                "10.0.0.1%3Aabc", "0.0.0.0%3A80", "255.255.255.255%3A80", "224.0.0.1%3A80", "%5B%3A%3A%5D%3A80",
                "%5Bff02%3A%3A1%5D%3A80", "%5B2001%3Adb8%3A%3A1%3A80", "999.1.1.1%3A80", "1.2.3%3A80",
                "10.0.0.1%3A80%2Fpath", "%5Bfe80%3A%3A1%25eth0%5D%3A80")) {
            cases.add(Arguments.of(base + "&a=" + address, "address"));
        }
        cases.add(Arguments.of(base + "&" + "p=1&".repeat(40), "parameters"));
        cases.add(Arguments.of(base + "&dn=" + "a".repeat(ShareLink.MAX_LINK_LENGTH), "too long"));
        cases.add(Arguments.of(base + "&dn=a b", "whitespace"));
        cases.add(Arguments.of(base + "\n&dn=a", "whitespace"));
        cases.add(Arguments.of("magnet:?dn=nohash", "info hash"));
        cases.add(Arguments.of("magnet:?xt=urn:btih:zzzz", "info hash"));
        cases.add(Arguments.of("magnet:?xt=urn:sha1:" + "a".repeat(40), "info hash"));
        cases.add(Arguments.of("magnet:?xt=urn:btih:" + "a".repeat(40) + "&x.pe=evil.com%3A80", "address"));
        cases.add(Arguments.of("https://relay.example.com/x/" + HASH32 + "?n=" + NODE32, "not a share link"));
        cases.add(Arguments.of("https://relay.example.com/s/" + HASH32 + "/extra?n=" + NODE32, "not a share link"));
        return cases.stream();
    }

    @ParameterizedTest(name = "{1}: {0}")
    @MethodSource("hostileLinks")
    void malformedOrHostileLinksAreRejectedWithAReasonThatNamesTheField(String link, String reason) {
        assertThatThrownBy(() -> ShareLink.parse(link)).isInstanceOf(ShareLinkException.class)
                .hasMessageContaining(reason);
    }

    @Test
    void theBuilderEnforcesTheSameLimitsAsTheParser() {
        assertThatThrownBy(() -> ShareLink.of(new byte[19], NODE, List.of(), List.of(), null, -1, null))
                .isInstanceOf(ShareLinkException.class).hasMessageContaining("info hash");
        assertThatThrownBy(() -> ShareLink.of(HASH, new byte[31], List.of(), List.of(), null, -1, null))
                .isInstanceOf(ShareLinkException.class).hasMessageContaining("NodeId");
        assertThatThrownBy(() -> ShareLink.of(HASH, NODE, List.of(URI.create("ftp://x.example.com")), List.of(), null, -1,
                null)).isInstanceOf(ShareLinkException.class).hasMessageContaining("relay");
        assertThatThrownBy(() -> ShareLink.of(HASH, NODE, List.of(), List.of("host.example.com:80"), null, -1, null))
                .isInstanceOf(ShareLinkException.class).hasMessageContaining("address");
        assertThatThrownBy(() -> ShareLink.of(HASH, null, List.of(), List.of(), null, -1, null).toPeerNexusUri())
                .isInstanceOf(ShareLinkException.class).hasMessageContaining("NodeId");
    }

    private static String bytesToHex(byte[] data) {
        StringBuilder out = new StringBuilder();
        for (byte b : data) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }
}
