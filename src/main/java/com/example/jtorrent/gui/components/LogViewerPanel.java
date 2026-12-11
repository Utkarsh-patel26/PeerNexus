package com.example.jtorrent.gui.components;

import com.example.jtorrent.gui.presenter.LogTailer;
import com.example.jtorrent.gui.presenter.LogTailer.Line;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/** The Log tab: follows the log file the logger writes, with a minimum level and a text filter. */
public class LogViewerPanel extends VBox {

    private static final int MAX_LINES = 5000;

    private final Supplier<Path> logFile;
    private final List<Line> all = new ArrayList<>();
    private final ListView<Line> view = new ListView<>();
    private final ComboBox<String> levelFilter = new ComboBox<>(
            FXCollections.observableArrayList("TRACE", "DEBUG", "INFO", "WARN", "ERROR"));
    private final TextField textFilter = new TextField();
    private final ToggleButton pause = new ToggleButton("Pause");
    private final Label hint = new Label();
    private final Timeline timeline;
    private LogTailer tailer;
    private Path tailed;

    /**
     * Create the panel.
     *
     * @param logFile the current log file (read again on every refresh, so a changed setting is followed); null if none
     */
    public LogViewerPanel(Supplier<Path> logFile) {
        this.logFile = logFile;
        setSpacing(6);
        setPadding(new Insets(8));
        levelFilter.setValue("INFO");
        textFilter.setPromptText("Filter text");
        HBox.setHgrow(textFilter, Priority.ALWAYS);
        Button clear = new Button("Clear");
        clear.setOnAction(e -> {
            all.clear();
            show();
        });
        Button copy = new Button("Copy");
        copy.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            StringBuilder text = new StringBuilder();
            view.getItems().forEach(line -> text.append(line.text()).append('\n'));
            content.putString(text.toString());
            Clipboard.getSystemClipboard().setContent(content);
        });
        levelFilter.setOnAction(e -> show());
        textFilter.textProperty().addListener((o, a, b) -> show());
        view.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(Line line, boolean empty) {
                super.updateItem(line, empty);
                setText(empty || line == null ? null : line.text());
                setStyle(empty || line == null ? "" : switch (line.level()) {
                    case "ERROR" -> "-fx-text-fill: #c62828;";
                    case "WARN" -> "-fx-text-fill: #b26a00;";
                    default -> "";
                });
            }
        });
        VBox.setVgrow(view, Priority.ALWAYS);
        getChildren().addAll(new HBox(8, new Label("Level:"), levelFilter, textFilter, pause, clear, copy), hint, view);
        timeline = new Timeline(new KeyFrame(Duration.seconds(1), e -> refresh()));
        timeline.setCycleCount(Timeline.INDEFINITE);
        timeline.play();
        refresh();
    }

    /** Read what the logger has written since the last refresh and show it. */
    public void refresh() {
        Path current = logFile.get();
        if (current == null) {
            hint.setText("No log file is configured: set one under Settings, Logging.");
            return;
        }
        hint.setText("Following " + current.toAbsolutePath());
        if (tailer == null || !current.equals(tailed)) {
            tailer = new LogTailer(current, MAX_LINES);
            tailed = current;
            all.clear();
        }
        if (pause.isSelected()) {
            return;
        }
        List<Line> fresh = tailer.poll();
        if (fresh.isEmpty()) {
            return;
        }
        all.addAll(fresh);
        while (all.size() > MAX_LINES) {
            all.remove(0);
        }
        show();
    }

    private void show() {
        view.setItems(FXCollections.observableArrayList(LogTailer.filter(all, levelFilter.getValue(),
                textFilter.getText())));
        view.scrollTo(view.getItems().size() - 1);
    }

    /** Stop following the file (when the window closes). */
    public void dispose() {
        timeline.stop();
    }
}
