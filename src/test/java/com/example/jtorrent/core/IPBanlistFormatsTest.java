package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Blocklist parsing and IPv4/IPv6 range matching, from files in src/test/resources/blocklists, plus persistence. */
@Timeout(20)
class IPBanlistFormatsTest {

    @TempDir
    Path tempDir;

    private static File resource(String name) throws Exception {
        return new File(IPBanlistFormatsTest.class.getResource("/blocklists/" + name).toURI());
    }

    @Test
    void p2pPlaintextRangesAreParsedWithTheirEdgesAndNamesContainingColons() throws Exception {
        IPBanlistManager banlist = new IPBanlistManager();

        int loaded = banlist.loadBlocklist(resource("p2p.txt"));

        assertThat(loaded).as("three valid ranges; comments, blank, garbage and 300.x lines skipped").isEqualTo(3);
        assertThat(banlist.isBanned("1.2.3.0")).as("range start").isTrue();
        assertThat(banlist.isBanned("1.2.3.255")).as("range end").isTrue();
        assertThat(banlist.isBanned("1.2.2.255")).as("just below").isFalse();
        assertThat(banlist.isBanned("1.2.4.0")).as("just above").isFalse();
        assertThat(banlist.isBanned("10.0.0.5")).as("name contained a colon").isTrue();
        assertThat(banlist.isBanned("192.168.7.7")).isTrue();
        assertThat(banlist.isBanned("192.168.7.8")).isFalse();
    }

    @Test
    void eMuleDatEntriesBelowAccessLevel128AreBlockedAndOthersAreNot() throws Exception {
        IPBanlistManager banlist = new IPBanlistManager();

        int loaded = banlist.loadBlocklist(resource("emule.dat"));

        assertThat(loaded).as("only the two entries with an access level under 128").isEqualTo(2);
        assertThat(banlist.isBanned("1.2.3.77")).as("zero padded octets are decimal").isTrue();
        assertThat(banlist.isBanned("10.20.30.40")).as("level 127 is filtered").isTrue();
        assertThat(banlist.isBanned("10.20.30.50")).isTrue();
        assertThat(banlist.isBanned("10.20.30.51")).isFalse();
        assertThat(banlist.isBanned("20.0.0.9")).as("level 128 is not filtered").isFalse();
        assertThat(banlist.isBanned("30.0.0.9")).as("level 200 is not filtered").isFalse();
    }

    @Test
    void ipv6CidrRangeAndMappedAddressesMatch() throws Exception {
        IPBanlistManager banlist = new IPBanlistManager();

        int loaded = banlist.loadBlocklist(resource("ipv6.txt"));

        assertThat(loaded).isEqualTo(4);
        assertThat(banlist.isBanned(InetAddress.getByName("2001:db8:ffff::1"))).as("inside the /32").isTrue();
        assertThat(banlist.isBanned(InetAddress.getByName("2001:db9::1"))).as("outside the /32").isFalse();
        assertThat(banlist.isBanned(InetAddress.getByName("2001:db8:1::abcd"))).isTrue();
        assertThat(banlist.isBanned(InetAddress.getByName("203.0.113.200"))).as("IPv4 CIDR in a mixed list").isTrue();
        assertThat(banlist.isBanned(InetAddress.getByName("203.0.114.1"))).isFalse();
        assertThat(banlist.isBanned("198.51.100.7")).as("IPv4-mapped IPv6 entry bans the IPv4 address").isTrue();
        assertThat(banlist.isBanned("::ffff:203.0.113.1")).as("and the mapped form of an IPv4 range").isTrue();
        assertThat(banlist.isBanned("2001:db8::")).isTrue();
    }

    @Test
    void anInetAddressIsMatchedByItsBytesNotByAHostLookup() throws Exception {
        IPBanlistManager banlist = new IPBanlistManager();
        banlist.banIP("2001:db8::1");

        assertThat(banlist.isBanned(InetAddress.getByName("2001:db8::1"))).isTrue();
        assertThat(banlist.isBanned(InetAddress.getByName("2001:db8::2"))).isFalse();
        assertThat(banlist.isBanned("not an address")).as("never resolves names").isFalse();
    }

    @Test
    void manualBansAndRangesSurviveAReload() throws Exception {
        Path file = tempDir.resolve("state").resolve("banlist.txt");
        IPBanlistManager first = new IPBanlistManager(file);
        first.banIP("5.6.7.8");
        first.banIP("2001:db8::99");
        first.banRange("9.9.9.0", "9.9.9.255");
        first.banIP("1.1.1.1");
        first.unbanIP("1.1.1.1");

        IPBanlistManager second = new IPBanlistManager(file);

        assertThat(second.isBanned("5.6.7.8")).isTrue();
        assertThat(second.isBanned(InetAddress.getByName("2001:db8::99"))).isTrue();
        assertThat(second.isBanned("9.9.9.200")).isTrue();
        assertThat(second.isBanned("1.1.1.1")).as("the unban was saved too").isFalse();
        assertThat(second.isBanned("5.6.7.9")).isFalse();
    }

    @Test
    void aCorruptOrMissingBanFileMeansAnEmptyList() throws Exception {
        Path file = tempDir.resolve("banlist.txt");
        Files.writeString(file, "###\n\u0000\u0001 binary junk\n8.8.8.8\n");

        IPBanlistManager banlist = new IPBanlistManager(file);

        assertThat(banlist.isBanned("8.8.8.8")).as("valid lines are kept, junk ignored").isTrue();
        assertThat(new IPBanlistManager(tempDir.resolve("missing.txt")).getBanCount()).isZero();
    }

    @Test
    void clearingTheListIsSavedToo() throws Exception {
        Path file = tempDir.resolve("banlist.txt");
        IPBanlistManager first = new IPBanlistManager(file);
        first.banIP("5.6.7.8");

        first.clear();

        assertThat(new IPBanlistManager(file).isBanned("5.6.7.8")).isFalse();
    }
}
