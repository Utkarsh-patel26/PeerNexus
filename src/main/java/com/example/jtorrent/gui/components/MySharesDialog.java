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
    HBox buttons = new HBox(8, pause, resume, remove);
    VBox root = new VBox(8, list, buttons, details);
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
    details.setText(info == null ? "" : String.join("\n", SharesPresenter.details(info)));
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
