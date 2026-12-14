package com.example.jtorrent.gui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.gui.components.DownloadManagerPanel;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.storage.FilePriority;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javafx.scene.Scene;
import javafx.scene.control.CheckBox;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;

/** Paste a share link, see its files, untick one, confirm: the session skips exactly that file. */
@ExtendWith(ApplicationExtension.class)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class FileChoiceDialogTest {

    static {
        System.setProperty("testfx.headless", "true");
        System.setProperty("glass.platform", "Monocle");
        System.setProperty("monocle.platform", "Headless");
        System.setProperty("prism.order", "sw");
        System.setProperty("prism.text", "t2k");
    }

    @TempDir
    static Path dir;

    private MainWindowController controller;
    private BorderPane layout;

    @Start
    void start(Stage stage) throws Exception {
        Path config = dir.resolve("config.json");
        Files.writeString(config, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"autoStart\": true, \"webPort\": 0, \"stateDirectory\": \""
                + dir.resolve("state").toString().replace("\\", "\\\\") + "\", \"downloadDirectory\": \""
                + dir.resolve("downloads").toString().replace("\\", "\\\\") + "\"}", StandardCharsets.UTF_8);
        JTorrentApplication.setLaunchArguments(List.of("--config", config.toString()));
        controller = new MainWindowController();
        layout = controller.createMainLayout();
        stage.setScene(new Scene(layout, 1000, 700));
        stage.show();
    }

    @Test
    void theFilesOfALinkAreListedAndOnlyTheTickedOnesAreKept(FxRobot robot) throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(dir.resolve("src")),
                    new long[] {40_000, 100_000, 60_000}, 16384, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, 16384).noise(com.example.jtorrent.support.TestIdentity.sender(dir))
                    .withMetadata(fixture.torrent.infoBytes()).stalling()) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(dir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "album", fixture.content.length, null)
                        .toPeerNexusUri();
                DownloadManagerPanel panel = controller.getDownloadManager();
                assertThat(panel).as("the downloads panel is in the window").isNotNull();

                robot.interact(() -> panel.addDownload(link, dir.resolve("downloads").toString()));

                await().atMost(Duration.ofSeconds(60)).until(() -> robot.lookup("#file-0").tryQuery().isPresent());
                assertThat(robot.lookup(".check-box").queryAllAs(CheckBox.class)).hasSize(3)
                        .allMatch(CheckBox::isSelected);
                robot.clickOn("#file-1");
                assertThat(robot.lookup("#file-1").queryAs(CheckBox.class).isSelected()).isFalse();
                robot.clickOn("OK");

                String hash = fixture.torrent.infoHashHex();
                TorrentSession session = controller.getServices().sessions().getSession(hash);
                await().atMost(Duration.ofSeconds(30)).until(() -> !session.isAwaitingFileSelection());
                assertThat(session.getFilePriority(0)).isEqualTo(FilePriority.NORMAL);
                assertThat(session.getFilePriority(1)).isEqualTo(FilePriority.SKIP);
                assertThat(session.getFilePriority(2)).isEqualTo(FilePriority.NORMAL);
            }
        }
    }
}
