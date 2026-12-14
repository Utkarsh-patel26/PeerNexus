package com.example.jtorrent.gui;

import com.example.jtorrent.core.AppServices;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.stage.Stage;

import java.io.File;
import java.util.List;

/**
 * Main JavaFX Application for JTorrent GUI.
 * Sets up the primary window and initializes the download manager.
 */
public class JTorrentApplication extends Application {

  private static final String APPLICATION_TITLE = "JTorrent - BitTorrent Client";
  private static final int WINDOW_WIDTH = 1200;
  private static final int WINDOW_HEIGHT = 800;

  private static volatile java.util.List<String> launchArguments = java.util.List.of();

  /**
   * The command-line options the desktop application was started with ({@code --config}, {@code -o}, limits ...).
   *
   * @param arguments options, already checked by the command line
   */
  public static void setLaunchArguments(java.util.List<String> arguments) {
    launchArguments = java.util.List.copyOf(arguments);
  }

  static java.util.List<String> launchArguments() {
    return launchArguments;
  }

  private MainWindowController mainController;
  private SystemTrayManager trayManager;
  private com.example.jtorrent.cli.InstanceHandoff handoff;

  /**
   * Start the application.
   *
   * @param primaryStage the primary window stage
   */
  @Override
  public void start(Stage primaryStage) {
    try {
      // Create main window controller
      mainController = new MainWindowController();
      javafx.scene.layout.BorderPane root = mainController.createMainLayout();

      // Create scene
      Scene scene = new Scene(root, WINDOW_WIDTH, WINDOW_HEIGHT);
      scene.getStylesheets().add(getClass().getResource("/styles/application.css").toExternalForm());

      // Set up drag and drop support
      setupDragAndDrop(scene);

      // Configure stage
      primaryStage.setTitle(APPLICATION_TITLE);
      primaryStage.setScene(scene);
      primaryStage.setWidth(WINDOW_WIDTH);
      primaryStage.setHeight(WINDOW_HEIGHT);

      // Set window icon if available
      try {
        Image icon = new Image(getClass().getResourceAsStream("/images/icon.png"));
        primaryStage.getIcons().add(icon);
      } catch (Exception e) {
        // Icon not found, continue without it
      }

      // Handle window close
      com.example.jtorrent.gui.presenter.CloseRequestPresenter closing =
          new com.example.jtorrent.gui.presenter.CloseRequestPresenter(mainController.getServices().config());
      primaryStage.setOnCloseRequest(event -> {
        if (closing.onCloseRequested(trayManager != null && trayManager.isInstalled())
            == com.example.jtorrent.gui.presenter.CloseRequestPresenter.Action.HIDE_TO_TRAY) {
          event.consume();
          primaryStage.hide();
          return;
        }
        if (trayManager != null) {
          trayManager.stop();
        }
        mainController.shutdown();
      });

      primaryStage.show();
      startTray(primaryStage);
      listenForLinks(primaryStage);
      registerLinkScheme();
    } catch (Exception e) {
      e.printStackTrace();
      // Avoid forcing a non-zero process exit for recoverable UI errors.
      // Let JavaFX tear down normally.
      javafx.application.Platform.exit();
    }
  }

  /** Windows: make peernexus:// links open this installation (this user only), each start so a move is repaired. */
  private void registerLinkScheme() {
    Thread.ofVirtual().name("register-link-scheme").start(() -> {
      try {
        com.example.jtorrent.platform.UriSchemeRegistrar.registerThisInstallation();
      } catch (java.io.IOException e) {
        // links can still be pasted into the window; the installer's own registration may have worked
      }
    });
  }

  /** Take the links that later starts of the program (a clicked peernexus:// link) hand over. */
  private void listenForLinks(Stage stage) {
    AppServices services = mainController.getServices();
    java.util.function.Consumer<String> open = link -> javafx.application.Platform.runLater(() -> {
      stage.show();
      stage.setIconified(false);
      stage.toFront();
      mainController.getDownloadManager().addDownload(link, services.config().getDownloadDirectory());
    });
    try {
      handoff = com.example.jtorrent.cli.InstanceHandoff.listen(
          java.nio.file.Path.of(services.config().getStateDirectory()), open::accept);
    } catch (java.io.IOException e) {
      // links clicked while this window is open then start a command-line download instead
    }
    // macOS delivers a clicked peernexus:// link to the running application as an event, not as an argument
    try {
      if (java.awt.Desktop.isDesktopSupported()
          && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_OPEN_URI)) {
        java.awt.Desktop.getDesktop().setOpenURIHandler(event -> open.accept(event.getURI().toString()));
      }
    } catch (UnsupportedOperationException | SecurityException e) {
      // no such event on this system
    }
  }

  /** Show the tray icon if this desktop has a tray. */
  private void startTray(Stage stage) {
    if (!com.example.jtorrent.gui.tray.AwtTrayPort.isAvailable()) {
      return;
    }
    AppServices services = mainController.getServices();
    Runnable showWindow = () -> javafx.application.Platform.runLater(() -> {
      stage.show();
      stage.setIconified(false);
      stage.toFront();
    });
    trayManager = new SystemTrayManager(new com.example.jtorrent.gui.tray.AwtTrayPort(), services.sessions(),
        () -> java.nio.file.Paths.get(services.config().getDownloadDirectory()).toAbsolutePath(),
        folder -> {
          java.nio.file.Files.createDirectories(folder);
          java.awt.Desktop.getDesktop().open(folder.toFile());
        },
        com.example.jtorrent.core.PeriodicRunner.system(), showWindow,
        () -> javafx.application.Platform.runLater(() -> {
          stage.show();
          stage.toFront();
          mainController.getDownloadManager().showAddTorrentDialog();
        }),
        () -> javafx.application.Platform.runLater(() -> {
          mainController.shutdown();
          javafx.application.Platform.exit();
        }));
    if (trayManager.start()) {
      // the window may now be hidden while the tray keeps the application alive
      javafx.application.Platform.setImplicitExit(false);
    }
  }

  /**
   * Set up drag and drop support for .torrent files and magnet links.
   *
   * @param scene the scene to add drag-and-drop handling to
   */
  private void setupDragAndDrop(Scene scene) {
    // Handle drag over - accept files and strings (for magnet links)
    scene.setOnDragOver(event -> {
      Dragboard db = event.getDragboard();
      if (db.hasFiles() || db.hasString()) {
        // Check if files are .torrent files or string is magnet link
        boolean accept = false;

        if (db.hasFiles()) {
          for (File file : db.getFiles()) {
            if (file.getName().toLowerCase().endsWith(".torrent")) {
              accept = true;
              break;
            }
          }
        }

        if (db.hasString()) {
          String text = db.getString();
          if (text != null && (text.toLowerCase().startsWith("magnet:")
              || com.example.jtorrent.share.ShareLink.isShareLink(text))) {
            accept = true;
          }
        }

        if (accept) {
          event.acceptTransferModes(TransferMode.COPY);
        }
      }
      event.consume();
    });

    // Handle drag entered - visual feedback
    scene.setOnDragEntered(event -> {
      Dragboard db = event.getDragboard();
      if (db.hasFiles() || db.hasString()) {
        scene.getRoot().setStyle("-fx-border-color: #4CAF50; -fx-border-width: 3; -fx-border-style: dashed;");
      }
      event.consume();
    });

    // Handle drag exited - remove visual feedback
    scene.setOnDragExited(event -> {
      scene.getRoot().setStyle("");
      event.consume();
    });

    // Handle drop
    scene.setOnDragDropped(event -> {
      Dragboard db = event.getDragboard();
      boolean success = false;

      if (db.hasFiles()) {
        List<File> files = db.getFiles();
        for (File file : files) {
          if (file.getName().toLowerCase().endsWith(".torrent")) {
            mainController.addTorrentFile(file);
            success = true;
          }
        }
      }

      if (db.hasString()) {
        String text = db.getString();
        if (text != null && (text.toLowerCase().startsWith("magnet:")
            || com.example.jtorrent.share.ShareLink.isShareLink(text))) {
          mainController.addMagnetLink(text);
          success = true;
        }
      }

      // Remove visual feedback
      scene.getRoot().setStyle("");

      event.setDropCompleted(success);
      event.consume();
    });
  }

  /**
   * Stop the application.
   */
  @Override
  public void stop() {
    if (handoff != null) {
      handoff.close();
    }
    if (mainController != null) {
      mainController.shutdown();
    }
  }
}
