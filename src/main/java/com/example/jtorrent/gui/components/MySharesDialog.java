package com.example.jtorrent.gui.components;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.gui.presenter.SharesPresenter;
import com.example.jtorrent.share.ShareInfo;
import com.example.jtorrent.share.ShareService;
import java.util.List;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

/** The list of shares with pause, resume and remove; it refreshes every two seconds while open. */
public final class MySharesDialog {

  private final AppServices services;
  private final ListView<ShareInfo> list = new ListView<>();
  private final TextArea details = new TextArea();
  private final Button pause = new Button("Pause");
  private final Button resume = new Button("Resume");
  private final Button remove = new Button("Remove");
  private final javafx.scene.control.ChoiceBox<String> expiry = new javafx.scene.control.ChoiceBox<>();
  private final javafx.scene.control.Spinner<Integer> copies = new javafx.scene.control.Spinner<>(0, 100_000, 0);
  private final Button setLimits = new Button("Set limits");

  /** The limits chosen in the window; the new shares get them too. */
  private com.example.jtorrent.share.ShareTerms chosenTerms() {
    int count;
    try {
      count = Integer.parseInt(copies.getEditor().getText().trim()); // what was typed, even before Enter
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Copies must be a whole number (0 for no limit)");
    }
    return SharesPresenter.terms(expiry.getValue(), count, java.time.Clock.systemUTC());
  }

  /**
   * Create the dialog.
   *
   * @param services the shared services
   */
  public MySharesDialog(AppServices services) {
    this.services = services;
  }

  /** Open the window. */
  public void show() {
    Stage stage = new Stage();
    stage.setTitle("My shares");
    list.setCellFactory(view -> new javafx.scene.control.ListCell<>() {
      @Override
      protected void updateItem(ShareInfo item, boolean empty) {
        super.updateItem(item, empty);
        setText(empty || item == null ? null : SharesPresenter.line(item));
      }
    });
    details.setEditable(false);
    details.setPrefRowCount(6);
    list.getSelectionModel().selectedItemProperty().addListener((o, was, now) -> select(now));
    pause.setOnAction(e -> act(info -> services.shares().pause(info.infoHash())));
    resume.setOnAction(e -> act(info -> services.shares().resume(info.infoHash())));
    remove.setOnAction(e -> act(info -> services.shares().unshare(info.infoHash())));
    Button shareFile = new Button("Share file...");
    Button shareFolder = new Button("Share folder...");
    CheckBox encrypted = new CheckBox("Private (encrypted)");
    shareFile.setOnAction(e -> {
      java.io.File chosen = new javafx.stage.FileChooser().showOpenDialog(stage);
      if (chosen != null) {
        create(chosen.toPath(), encrypted.isSelected());
      }
    });
    shareFolder.setOnAction(e -> {
      java.io.File chosen = new javafx.stage.DirectoryChooser().showDialog(stage);
      if (chosen != null) {
        create(chosen.toPath(), encrypted.isSelected());
      }
    });
    expiry.getItems().setAll(SharesPresenter.EXPIRY_CHOICES);
    expiry.getSelectionModel().selectFirst();
    copies.setPrefWidth(90);
    copies.setEditable(true);
    setLimits.setOnAction(e -> {
      com.example.jtorrent.share.ShareTerms terms;
      try {
        terms = chosenTerms(); // read on this thread: the controls belong to it
      } catch (IllegalArgumentException ex) {
        new Alert(Alert.AlertType.WARNING, ex.getMessage()).show();
        return;
      }
      act(info -> services.shares().setTerms(info.infoHash(), terms));
    });
    HBox buttons = new HBox(8, shareFile, shareFolder, encrypted, pause, resume, remove);
    HBox limits = new HBox(8, new javafx.scene.control.Label("Stops after:"), expiry,
        new javafx.scene.control.Label("Copies (0 = no limit):"), copies, setLimits);
    VBox root = new VBox(8, list, buttons, limits, details);
    root.setPadding(new Insets(12));
    VBox.setVgrow(list, javafx.scene.layout.Priority.ALWAYS);
    stage.setScene(new Scene(root, 640, 460));
    refresh();
    Timeline timer = new Timeline(new KeyFrame(Duration.seconds(2), e -> refresh()));
    timer.setCycleCount(Timeline.INDEFINITE);
    timer.play();
    stage.setOnHidden(e -> timer.stop());
    stage.show();
  }

  private void refresh() {
    ShareService shares = services.shares();
    String selected = list.getSelectionModel().getSelectedItem() == null ? null
        : list.getSelectionModel().getSelectedItem().infoHash();
    List<ShareInfo> infos = shares.shares().stream().map(share -> shares.info(share.infoHash())).toList();
    list.getItems().setAll(infos);
    for (int i = 0; i < infos.size(); i++) {
      if (infos.get(i).infoHash().equals(selected)) {
        list.getSelectionModel().select(i);
      }
    }
    select(list.getSelectionModel().getSelectedItem());
  }

  private void select(ShareInfo info) {
    pause.setDisable(info == null || !SharesPresenter.canPause(info));
    resume.setDisable(info == null || !SharesPresenter.canResume(info));
    remove.setDisable(info == null);
    setLimits.setDisable(info == null);
    details.setText(info == null ? "" : String.join("\n", SharesPresenter.details(info)));
  }

  /** Share a file or folder on a background thread and show the link to send when it is ready. */
  private void create(java.nio.file.Path path, boolean encrypted) {
    com.example.jtorrent.share.ShareTerms terms;
    try {
      terms = chosenTerms();
    } catch (IllegalArgumentException e) {
      new Alert(Alert.AlertType.WARNING, e.getMessage()).show();
      return;
    }
    Thread.ofVirtual().name("share-create").start(() -> {
      try {
        ShareService shares = services.shares();
        com.example.jtorrent.share.Share share = shares.createShare(path,
            encrypted ? com.example.jtorrent.share.ShareOptions.encrypted()
                : com.example.jtorrent.share.ShareOptions.defaults(), null).result().get();
        if (terms != com.example.jtorrent.share.ShareTerms.NONE) {
          shares.setTerms(share.infoHash(), terms);
        }
        com.example.jtorrent.identity.NodeIdentity me = new com.example.jtorrent.identity.IdentityStore(
            java.nio.file.Path.of(services.config().getStateDirectory())).loadOrCreate();
        String link = shares.linksFor(share, me, services.linkRelays(), services.linkAddresses()).peerNexus();
        Platform.runLater(() -> {
          refresh();
          TextArea text = new TextArea(link);
          text.setEditable(false);
          text.setWrapText(true);
          Alert alert = new Alert(Alert.AlertType.INFORMATION);
          alert.setTitle("Share ready");
          alert.setHeaderText(encrypted ? "Send this whole link: it holds the key" : "Send this link");
          alert.getDialogPane().setContent(text);
          alert.show();
        });
      } catch (java.util.concurrent.ExecutionException e) {
        String message = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
        Platform.runLater(() -> new Alert(Alert.AlertType.WARNING, message).show());
      } catch (Exception e) {
        Platform.runLater(() -> new Alert(Alert.AlertType.WARNING, e.getMessage()).show());
      }
    });
  }

  private interface Action {
    void run(ShareInfo info) throws Exception;
  }

  private void act(Action action) {
    ShareInfo info = list.getSelectionModel().getSelectedItem();
    if (info == null) {
      return;
    }
    Thread.ofVirtual().name("share-action").start(() -> {
      try {
        action.run(info);
        Platform.runLater(this::refresh);
      } catch (Exception e) {
        Platform.runLater(() -> new Alert(Alert.AlertType.WARNING, e.getMessage()).show());
      }
    });
  }
}
