package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.core.IPBanlistManager;
import com.example.jtorrent.gui.presenter.BlocklistPresenter.Outcome;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The settings dialog's "Import blocklist" action, without JavaFX. */
class BlocklistPresenterTest {

    @TempDir
    Path tempDir;

    private static File resource(String name) throws Exception {
        return new File(BlocklistPresenterTest.class.getResource("/blocklists/" + name).toURI());
    }

    @Test
    void importingAP2pListReportsHowManyEntriesWereLoadedAndTheyTakeEffect() throws Exception {
        IPBanlistManager banlist = new IPBanlistManager();
        BlocklistPresenter presenter = new BlocklistPresenter(banlist::loadBlocklist);

        Outcome outcome = presenter.importFrom(resource("p2p.txt"));

        assertThat(outcome.ok()).isTrue();
        assertThat(outcome.entries()).isEqualTo(3);
        assertThat(outcome.message()).isEqualTo("Imported 3 entries from p2p.txt");
        assertThat(banlist.isBanned("1.2.3.4")).isTrue();
    }

    @Test
    void anEmuleDatFileIsAccepted() throws Exception {
        IPBanlistManager banlist = new IPBanlistManager();

        Outcome outcome = new BlocklistPresenter(banlist::loadBlocklist).importFrom(resource("emule.dat"));

        assertThat(outcome.ok()).isTrue();
        assertThat(outcome.entries()).isEqualTo(2);
    }

    @Test
    void aFileWithNoUsableEntriesIsReportedAsAFailure() throws Exception {
        Path junk = Files.writeString(tempDir.resolve("notes.txt"), "hello\nworld\n");
        IPBanlistManager banlist = new IPBanlistManager();

        Outcome outcome = new BlocklistPresenter(banlist::loadBlocklist).importFrom(junk.toFile());

        assertThat(outcome.ok()).isFalse();
        assertThat(outcome.entries()).isZero();
        assertThat(outcome.message()).isEqualTo("No blocklist entries found in notes.txt "
                + "(supported: P2P plaintext, eMule .dat, CIDR, ranges, single addresses)");
    }

    @Test
    void aMissingFileIsReportedAndNothingIsImported() {
        IPBanlistManager banlist = new IPBanlistManager();

        Outcome outcome = new BlocklistPresenter(banlist::loadBlocklist).importFrom(tempDir.resolve("gone.txt").toFile());

        assertThat(outcome.ok()).isFalse();
        assertThat(outcome.message()).startsWith("Cannot read");
    }

    @Test
    void noFileChosenDoesNothing() {
        Outcome outcome = new BlocklistPresenter(file -> {
            throw new AssertionError("must not be called");
        }).importFrom(null);

        assertThat(outcome.ok()).isFalse();
        assertThat(outcome.message()).isEqualTo("No file chosen");
    }
}
