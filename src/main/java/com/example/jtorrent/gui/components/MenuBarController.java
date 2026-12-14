package com.example.jtorrent.gui.components;

import com.example.jtorrent.gui.MainWindowController;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.stage.Stage;

/**
 * Controller for the application menu bar.
 */
public class MenuBarController {

  private final MainWindowController mainController;
  private MenuBar menuBar;

  public MenuBarController(MainWindowController mainController) {
    this.mainController = mainController;
  }

  /**
   * Create the menu bar.
   *
   * @return the menu bar
   */
  public MenuBar createMenuBar() {
    menuBar = new MenuBar();

    // File menu
    Menu fileMenu = new Menu("File");
    MenuItem addTorrent = new MenuItem("Add Torrent...");
    addTorrent.setOnAction(e -> mainController.getDownloadManager().showAddTorrentDialog());
    MenuItem addMagnet = new MenuItem("Open Link...");
    addMagnet.setOnAction(e -> mainController.getDownloadManager().showAddMagnetDialog());
    MenuItem createTorrent = new MenuItem("Create Torrent...");
    createTorrent.setOnAction(e -> showCreateTorrent());
    MenuItem exit = new MenuItem("Exit");
    exit.setOnAction(e -> System.exit(0));
    fileMenu.getItems().addAll(addTorrent, addMagnet, createTorrent, new SeparatorMenuItem(), exit);

    // View menu
    Menu viewMenu = new Menu("View");
    MenuItem refresh = new MenuItem("Refresh");
    refresh.setOnAction(e -> mainController.getDownloadManager().refresh());
    viewMenu.getItems().add(refresh);

    // Tools menu
    Menu toolsMenu = new Menu("Tools");
    MenuItem settings = new MenuItem("Settings");
    settings.setOnAction(e -> showSettings());
    MenuItem network = new MenuItem("Network...");
    network.setOnAction(e -> mainController.checkNetwork(text -> {
      javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION,
          text);
      alert.setTitle("Network");
      alert.setHeaderText("How this computer can be reached");
      alert.show();
    }));
    MenuItem myShares = new MenuItem("My shares...");
    myShares.setOnAction(e -> new MySharesDialog(mainController.getServices()).show());
    toolsMenu.getItems().addAll(settings, myShares, network);

    // Help menu
    Menu helpMenu = new Menu("Help");
    MenuItem about = new MenuItem("About");
    about.setOnAction(e -> showAbout());
    MenuItem diagnostics = new MenuItem("Save diagnostics...");
    diagnostics.setOnAction(e -> saveDiagnostics(menuBar));
    helpMenu.getItems().addAll(about, diagnostics);

    menuBar.getMenus().addAll(fileMenu, viewMenu, toolsMenu, helpMenu);
    return menuBar;
  }

  private void showSettings() {
    SettingsDialog dialog = new SettingsDialog(
        (Stage) menuBar.getScene().getWindow(),
        mainController.getServices());
    dialog.showAndWait();

    // If config changed, apply to running sessions
    if (dialog.isConfigChanged()) {
      mainController.applyConfigChanges();
    }
  }

  private void saveDiagnostics(MenuBar bar) {
    javafx.stage.DirectoryChooser chooser = new javafx.stage.DirectoryChooser();
    chooser.setTitle("Save diagnostics to");
    java.io.File directory = chooser.showDialog(bar.getScene().getWindow());
    if (directory == null) {
      return;
    }
    javafx.scene.control.Alert alert;
    try {
      java.nio.file.Path file = mainController.saveDiagnostics(directory.toPath());
      alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION,
          "Diagnostics saved to " + file);
    } catch (java.io.IOException e) {
      alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR,
          "Could not save diagnostics: " + e.getMessage());
    }
    alert.setHeaderText(null);
    alert.showAndWait();
  }

  private void showAbout() {
    AboutDialog dialog = new AboutDialog((Stage) menuBar.getScene().getWindow(),
        new com.example.jtorrent.gui.presenter.IdentityPresenter(new com.example.jtorrent.identity.IdentityStore(
            java.nio.file.Path.of(mainController.getConfig().getStateDirectory()))));
    dialog.showAndWait();
  }

  private void showCreateTorrent() {
    TorrentCreatorDialog dialog = new TorrentCreatorDialog();
    dialog.initOwner((Stage) menuBar.getScene().getWindow());
    dialog.show();
  }
}
