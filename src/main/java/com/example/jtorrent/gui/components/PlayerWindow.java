package com.example.jtorrent.gui.components;

import com.example.jtorrent.gui.presenter.PlayerViewPresenter;
import com.example.jtorrent.gui.presenter.PlayerViewPresenter.KeyAction;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerService;
import java.io.File;
import java.util.List;
import java.util.Map;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.media.MediaView;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

/**
 * The player window: play and pause, a seek bar that shows which parts of the file are downloaded, volume, speed,
 * subtitle and audio menus, full screen and keyboard shortcuts. The picture comes from mpv in its own window (mpv draws
 * its own controls there too); with the JavaFX fallback the picture is drawn in this window.
 */
public final class PlayerWindow {

  private final PlayerService player;
  private final Stage stage = new Stage();
  private final Button playPause = new Button("Play");
  private final Label timeLabel = new Label("0:00 / 0:00");
  private final Label statusLabel = new Label();
  private final Label titleLabel = new Label();
  private final Slider seek = new Slider(0, 1, 0);
  private final Canvas ranges = new Canvas(10, 6);
  private final Slider volume = new Slider(0, 100, 100);
  private final MenuButton speedMenu = new MenuButton("1x");
  private final MenuButton audioMenu = new MenuButton("Audio");
  private final MenuButton subtitleMenu = new MenuButton("Subtitles");
  private final StackPane picture = new StackPane();
  private final Timeline refresh = new Timeline(new KeyFrame(Duration.millis(400), e -> refresh()));
  private boolean dragging;
  private Map<String, Object> last = Map.of();
  private double speed = 1.0;
  private int volumeBeforeMute = 100;
  private String shownTracks = "";

  /**
   * Create the window.
   *
   * @param player the player to show and drive
   */
  public PlayerWindow(PlayerService player) {
    this.player = player;
    build();
  }

  private void build() {
    titleLabel.setStyle("-fx-text-fill: white; -fx-font-size: 14px;");
    statusLabel.setStyle("-fx-text-fill: #ffcc66;");
    picture.setStyle("-fx-background-color: black;");
    picture.setMinSize(480, 270);
    Label hint = new Label("The picture opens in mpv's own window when mpv is installed.");
    hint.setStyle("-fx-text-fill: #888888;");
    picture.getChildren().add(hint);

    playPause.setOnAction(e -> togglePause());
    seek.setMaxWidth(Double.MAX_VALUE);
    seek.setOnMousePressed(e -> dragging = true);
    seek.setOnMouseReleased(e -> {
      dragging = false;
      long duration = last.get("durationMs") instanceof Number n ? n.longValue() : 0;
      long target = (long) (seek.getValue() * duration);
      run(() -> player.seek(target, !"paused".equals(last.get("state"))));
    });
    StackPane seekBar = new StackPane(ranges, seek);
    seekBar.setAlignment(Pos.BOTTOM_CENTER);
    ranges.widthProperty().bind(seekBar.widthProperty());
    seekBar.widthProperty().addListener((o, a, b) -> drawRanges());
    HBox.setHgrow(seekBar, Priority.ALWAYS);

    volume.setPrefWidth(90);
    volume.valueProperty().addListener((o, a, b) -> {
      if (volume.isValueChanging()) {
        int percent = b.intValue();
        run(() -> player.setVolume(percent));
      }
    });
    volume.setOnMouseReleased(e -> {
      int percent = (int) volume.getValue();
      run(() -> player.setVolume(percent));
    });

    for (double s : PlayerViewPresenter.SPEEDS) {
      MenuItem item = new MenuItem(label(s));
      item.setOnAction(e -> setSpeed(s));
      speedMenu.getItems().add(item);
    }

    Button fullscreen = new Button("Full screen");
    fullscreen.setOnAction(e -> stage.setFullScreen(!stage.isFullScreen()));
    Button stop = new Button("Stop");
    stop.setOnAction(e -> {
      player.stop();
      stage.close();
    });

    HBox controls = new HBox(8, playPause, timeLabel, seekBar, volume, speedMenu, audioMenu, subtitleMenu, fullscreen,
        stop);
    controls.setAlignment(Pos.CENTER);
    controls.setPadding(new Insets(8));
    controls.setStyle("-fx-background-color: #202020;");
    for (var node : controls.getChildren()) {
      if (node instanceof Label label) {
        label.setStyle("-fx-text-fill: white;");
      }
    }
    VBox bottom = new VBox(2, statusLabel, controls);
    bottom.setStyle("-fx-background-color: #202020;");
    bottom.setPadding(new Insets(0, 8, 0, 8));
    BorderPane root = new BorderPane(picture);
    root.setTop(titleLabel);
    BorderPane.setMargin(titleLabel, new Insets(6, 8, 6, 8));
    root.setBottom(bottom);
    root.setStyle("-fx-background-color: #202020;");

    Scene scene = new Scene(root, 900, 560);
    scene.setOnKeyPressed(e -> {
      KeyAction action = PlayerViewPresenter.keyAction(e.getCode().name(), e.isShiftDown());
      if (action != KeyAction.NONE) {
        apply(action);
        e.consume();
      }
    });
    stage.setScene(scene);
    stage.setTitle("PeerNexus player");
    stage.setOnHidden(e -> refresh.stop());
    refresh.setCycleCount(Timeline.INDEFINITE);
  }

  /** Show the window and follow the player. */
  public void show() {
    stage.show();
    refresh.play();
    refresh();
  }

  /** @return the stage, for tests */
  public Stage stage() {
    return stage;
  }

  private void apply(KeyAction action) {
    long step = PlayerViewPresenter.seekStep(action);
    if (step != 0) {
      long position = last.get("positionMs") instanceof Number n ? n.longValue() : 0;
      long duration = last.get("durationMs") instanceof Number n ? n.longValue() : 0;
      long target = PlayerViewPresenter.seekTarget(position, step, duration);
      run(() -> player.seek(target, !"paused".equals(last.get("state"))));
      return;
    }
    switch (action) {
      case TOGGLE_PAUSE -> togglePause();
      case VOLUME_UP -> volume.setValue(Math.min(100, volume.getValue() + 5));
      case VOLUME_DOWN -> volume.setValue(Math.max(0, volume.getValue() - 5));
      case MUTE -> {
        if (volume.getValue() > 0) {
          volumeBeforeMute = (int) volume.getValue();
          volume.setValue(0);
        } else {
          volume.setValue(volumeBeforeMute);
        }
      }
      case FULLSCREEN -> stage.setFullScreen(!stage.isFullScreen());
      case EXIT_FULLSCREEN -> stage.setFullScreen(false);
      case FASTER -> setSpeed(PlayerViewPresenter.nextSpeed(speed, true));
      case SLOWER -> setSpeed(PlayerViewPresenter.nextSpeed(speed, false));
      default -> { }
    }
    if (action == KeyAction.VOLUME_UP || action == KeyAction.VOLUME_DOWN || action == KeyAction.MUTE) {
      int percent = (int) volume.getValue();
      run(() -> player.setVolume(percent));
    }
  }

  private void togglePause() {
    boolean playing = "playing".equals(last.get("state"));
    run(() -> {
      if (playing) {
        player.pause();
      } else {
        player.resume();
      }
    });
  }

  private void setSpeed(double value) {
    speed = value;
    speedMenu.setText(label(value));
    run(() -> player.setSpeed(value));
  }

  private static String label(double speed) {
    return (speed == Math.rint(speed) ? String.valueOf((int) speed) : String.valueOf(speed)) + "x";
  }

  /** A command the person asked for, off the JavaFX thread (mpv may take a moment to answer). */
  private interface Command {
    void run() throws PlayerException;
  }

  private void run(Command command) {
    Thread.ofVirtual().name("player-command").start(() -> {
      try {
        command.run();
      } catch (PlayerException e) {
        Platform.runLater(() -> statusLabel.setText(e.getMessage()));
      }
    });
  }

  private void refresh() {
    Map<String, Object> snapshot = player.snapshot();
    last = snapshot;
    titleLabel.setText(String.valueOf(snapshot.getOrDefault("file", "")).replace("null", ""));
    String state = String.valueOf(snapshot.get("state"));
    playPause.setText(state.equals("playing") ? "Pause" : "Play");
    long position = snapshot.get("positionMs") instanceof Number n ? n.longValue() : 0;
    long duration = snapshot.get("durationMs") instanceof Number n ? n.longValue() : 0;
    timeLabel.setText(PlayerViewPresenter.time(position) + " / " + PlayerViewPresenter.time(duration));
    if (!dragging) {
      seek.setValue(PlayerViewPresenter.fraction(snapshot));
    }
    statusLabel.setText(PlayerViewPresenter.statusLine(snapshot));
    drawRanges();
    fillTracks(snapshot);
    var javaFx = player.current() == null ? null : player.current().backend();
    if (javaFx instanceof com.example.jtorrent.player.JavaFxMediaBackend fx && fx.mediaPlayer() != null
        && picture.getChildren().stream().noneMatch(n -> n instanceof MediaView)) {
      MediaView view = new MediaView(fx.mediaPlayer());
      view.fitWidthProperty().bind(picture.widthProperty());
      view.fitHeightProperty().bind(picture.heightProperty());
      picture.getChildren().setAll(view);
    }
  }

  private void drawRanges() {
    GraphicsContext g = ranges.getGraphicsContext2D();
    g.clearRect(0, 0, ranges.getWidth(), ranges.getHeight());
    g.setFill(Color.web("#3a3a3a"));
    g.fillRect(0, 0, ranges.getWidth(), ranges.getHeight());
    g.setFill(Color.web("#4fa3ff"));
    for (double[] range : PlayerViewPresenter.downloadedRanges(last)) {
      g.fillRect(range[0] * ranges.getWidth(), 0, (range[1] - range[0]) * ranges.getWidth(), ranges.getHeight());
    }
  }

  private void fillTracks(Map<String, Object> snapshot) {
    String key = String.valueOf(snapshot.get("audioTracks")) + snapshot.get("subtitleTracks");
    if (key.equals(shownTracks)) {
      return;
    }
    shownTracks = key;
    audioMenu.getItems().clear();
    ToggleGroup audioGroup = new ToggleGroup();
    for (Object item : list(snapshot.get("audioTracks"))) {
      Map<?, ?> track = (Map<?, ?>) item;
      RadioMenuItem entry = new RadioMenuItem(String.valueOf(track.get("label")));
      entry.setToggleGroup(audioGroup);
      entry.setSelected(Boolean.TRUE.equals(track.get("selected")));
      int id = ((Number) track.get("id")).intValue();
      entry.setOnAction(e -> run(() -> player.selectAudio(id)));
      audioMenu.getItems().add(entry);
    }
    audioMenu.setDisable(audioMenu.getItems().isEmpty());
    subtitleMenu.getItems().clear();
    ToggleGroup subtitleGroup = new ToggleGroup();
    RadioMenuItem off = new RadioMenuItem("Off");
    off.setToggleGroup(subtitleGroup);
    off.setOnAction(e -> run(() -> player.selectSubtitle(-1)));
    subtitleMenu.getItems().add(off);
    boolean any = false;
    for (Object item : list(snapshot.get("subtitleTracks"))) {
      Map<?, ?> track = (Map<?, ?>) item;
      RadioMenuItem entry = new RadioMenuItem(String.valueOf(track.get("label")));
      entry.setToggleGroup(subtitleGroup);
      boolean selected = Boolean.TRUE.equals(track.get("selected"));
      entry.setSelected(selected);
      any |= selected;
      int id = ((Number) track.get("id")).intValue();
      entry.setOnAction(e -> run(() -> player.selectSubtitle(id)));
      subtitleMenu.getItems().add(entry);
    }
    off.setSelected(!any);
    MenuItem add = new MenuItem("Add a subtitle file...");
    add.setOnAction(e -> {
      FileChooser chooser = new FileChooser();
      chooser.setTitle("Subtitle file");
      chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Subtitles", "*.srt", "*.ass", "*.ssa",
          "*.vtt", "*.sub"));
      File file = chooser.showOpenDialog(stage);
      if (file != null) {
        run(() -> player.addSubtitle(file.toPath()));
      }
    });
    subtitleMenu.getItems().add(add);
  }

  private static List<?> list(Object value) {
    return value instanceof List<?> l ? l : List.of();
  }

  /**
   * Show a message when playing could not start.
   *
   * @param owner the window to show it over
   * @param message the reason
   */
  public static void showError(Stage owner, String message) {
    Alert alert = new Alert(Alert.AlertType.WARNING);
    alert.initOwner(owner);
    alert.setTitle("Play");
    alert.setHeaderText("Cannot play this file");
    alert.setContentText(message);
    alert.show();
  }
}
