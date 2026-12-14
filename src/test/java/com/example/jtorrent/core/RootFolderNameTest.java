package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.PathSanitizer.TargetOs;
import org.junit.jupiter.api.Test;

/** The folder a multi-file torrent is saved in is named after the torrent, made safe for the system. */
class RootFolderNameTest {

    @Test
    void windowsRenamesDevicesAndReplacesForbiddenCharacters() {
        assertThat(TorrentSession.rootFolderName("CON", TargetOs.WINDOWS)).isEqualTo("_CON");
        assertThat(TorrentSession.rootFolderName("My: Album?", TargetOs.WINDOWS)).isEqualTo("My_ Album_");
        assertThat(TorrentSession.rootFolderName("album...", TargetOs.WINDOWS)).isEqualTo("album");
    }

    @Test
    void linuxKeepsWhatIsLegalThere() {
        assertThat(TorrentSession.rootFolderName("My: Album?", TargetOs.LINUX)).isEqualTo("My: Album?");
        assertThat(TorrentSession.rootFolderName("CON", TargetOs.LINUX)).isEqualTo("CON");
    }

    @Test
    void aSeparatorInTheNameBecomesAnUnderscoreOnEverySystem() {
        for (TargetOs os : TargetOs.values()) {
            assertThat(TorrentSession.rootFolderName("a/b", os)).as(os.name()).isEqualTo("a_b");
        }
    }

    @Test
    void aNameThatCannotBeAFolderBecomesTorrent() {
        for (TargetOs os : TargetOs.values()) {
            assertThat(TorrentSession.rootFolderName("..", os)).as(os.name()).isEqualTo("torrent");
            assertThat(TorrentSession.rootFolderName(".", os)).isEqualTo("torrent");
            assertThat(TorrentSession.rootFolderName("", os)).isEqualTo("torrent");
            assertThat(TorrentSession.rootFolderName("C:", os)).isEqualTo("torrent");
        }
    }
}
