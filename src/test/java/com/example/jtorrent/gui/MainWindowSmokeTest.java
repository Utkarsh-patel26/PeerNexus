package com.example.jtorrent.gui;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.util.BuildInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxRobot;
import org.testfx.api.FxToolkit;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;

/** Builds the real main window headless (Monocle) and checks the tabs this release wires in. */
@ExtendWith(ApplicationExtension.class)
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class MainWindowSmokeTest {

    static {
        System.setProperty("testfx.headless", "true");
        System.setProperty("glass.platform", "Monocle");
        System.setProperty("monocle.platform", "Headless");
        System.setProperty("prism.order", "sw");
        System.setProperty("prism.text", "t2k");
    }

    private static Path dir;
    private MainWindowController controller;
    private BorderPane layout;

    @Start
    void start(Stage stage) throws Exception {
        if (dir == null) {
            dir = Files.createTempDirectory("peernexus-smoke");
        }
        JTorrentApplication.setLaunchArguments(List.of("--config", dir.resolve("config.json").toString()));
        controller = new MainWindowController();
        layout = controller.createMainLayout();
        stage.setScene(new Scene(layout, 1000, 700));
        stage.show();
    }

    @Test
    void assertHelpOffersSaveDiagnosticsAndItWritesADumpWithoutThePassword(FxRobot robot) throws Exception {
        javafx.scene.control.MenuBar menuBar = robot.lookup(".menu-bar").queryAs(javafx.scene.control.MenuBar.class);
        List<String> help = menuBar.getMenus().stream().filter(m -> m.getText().equals("Help"))
                .flatMap(m -> m.getItems().stream()).map(javafx.scene.control.MenuItem::getText).toList();
        assertThat(help).contains("About", "Save diagnostics...");

        controller.getConfig().setWebPassword("smoke-secret-pw");
        Path target = Files.createDirectories(dir.resolve("diag"));
        Path file = controller.saveDiagnostics(target);

        assertThat(file).isNotNull().exists().hasParent(target);
        String text = Files.readString(file);
        assertThat(text).contains("JTorrent Diagnostic Dump").contains("webPassword: ").doesNotContain("smoke-secret-pw");
    }

    @Test
    void assertTheWindowShowsTheSpeedLogAndTrackerTabsAndTheRealVersion(FxRobot robot) throws Exception {
        TabPane tabs = robot.lookup(".details-tab-pane").queryAs(TabPane.class);

        assertThat(tabs).isNotNull();
        List<String> titles = tabs.getTabs().stream().map(Tab::getText).toList();
        assertThat(titles).contains("Speed", "Log", "Trackers", "Files", "Pieces");

        java.util.concurrent.atomic.AtomicReference<com.example.jtorrent.gui.components.AboutDialog> about =
                new java.util.concurrent.atomic.AtomicReference<>();
        FxToolkit.setupFixture(() -> {
            about.set(new com.example.jtorrent.gui.components.AboutDialog((Stage) layout.getScene().getWindow(),
                    new com.example.jtorrent.gui.presenter.IdentityPresenter(
                            new com.example.jtorrent.identity.IdentityStore(dir.resolve("about-state")))));
            about.get().show();
        });
        assertThat(BuildInfo.version()).isNotBlank().doesNotContain("${");
        assertThat(robot.lookup("Version " + BuildInfo.version()).queryAs(Label.class)).isNotNull();
        assertThat(robot.lookup("#node-id").queryAs(Label.class).getText()).matches("Node ID: [a-z2-7]{52}");
        FxToolkit.setupFixture(() -> about.get().close());

        FxToolkit.setupFixture(controller::shutdown);
    }
}
