package com.example.jtorrent.gui.components;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.gui.presenter.StreamActionPresenter;
import com.example.jtorrent.streaming.StreamingManager;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.util.Duration;

import java.util.List;

/**
 * Panel displaying files in a torrent with progress indicators.
 */
public class FileListPanel extends BorderPane {

    private TableView<FileInfo> fileTable;
    private ObservableList<FileInfo> files;
    private TorrentSession session;
    private Timeline refreshTimeline;
    private boolean filesLoaded = false;
    private StreamingProvider streamingProvider;
    private com.example.jtorrent.player.PlayerService player;

    /** Gives the stream server, starting it if needed (it can move to another port when the settings change). */
    @FunctionalInterface
    public interface StreamingProvider {
        StreamingManager get() throws Exception;
    }

    public FileListPanel() {
        this.files = FXCollections.observableArrayList();
        initializeUI();
        startAutoRefresh();
    }

    private void initializeUI() {
        fileTable = new TableView<>();
        @SuppressWarnings("deprecation")
        var policy = TableView.CONSTRAINED_RESIZE_POLICY;
        fileTable.setColumnResizePolicy(policy);

        // Name column
        TableColumn<FileInfo, String> nameCol = new TableColumn<>("File Name");
        nameCol.setCellValueFactory(data -> data.getValue().nameProperty());
        nameCol.setPrefWidth(400);

        // Size column
        TableColumn<FileInfo, String> sizeCol = new TableColumn<>("Size");
        sizeCol.setCellValueFactory(data -> data.getValue().sizeProperty());
        sizeCol.setPrefWidth(100);

        // Progress column
        TableColumn<FileInfo, Double> progressCol = new TableColumn<>("Progress");
        progressCol.setCellValueFactory(data -> data.getValue().progressProperty().asObject());
        progressCol.setPrefWidth(100);
        progressCol.setCellFactory(column -> new TableCell<FileInfo, Double>() {
            @Override
            protected void updateItem(Double progress, boolean empty) {
                super.updateItem(progress, empty);
                if (empty || progress == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    ProgressBar progressBar = new ProgressBar(progress / 100.0);
                    progressBar.setPrefWidth(80);
                    setGraphic(progressBar);
                    setText(String.format("%.1f%%", progress));
                }
            }
        });

        // Priority column
        TableColumn<FileInfo, String> priorityCol = new TableColumn<>("Priority");
        priorityCol.setCellValueFactory(data -> data.getValue().priorityProperty());
        priorityCol.setPrefWidth(100);

        fileTable.getColumns().addAll(List.of(nameCol, sizeCol, progressCol, priorityCol));
        fileTable.setItems(files);

        MenuItem play = new MenuItem("Play");
        play.setOnAction(e -> playSelected());
        MenuItem stream = new MenuItem("Stream");
        stream.setOnAction(e -> streamSelected());
        fileTable.setContextMenu(new ContextMenu(play, stream));
        fileTable.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && fileTable.getSelectionModel().getSelectedItem() != null) {
                playSelected();
            }
        });

        VBox.setVgrow(fileTable, Priority.ALWAYS);
        setCenter(fileTable);
        setPadding(new Insets(10));
    }

    /**
     * Where the Stream action gets its stream server.
     *
     * @param provider stream server provider
     */
    public void setStreamingProvider(StreamingProvider provider) {
        this.streamingProvider = provider;
    }

    /**
     * Where the Play action gets the player.
     *
     * @param player the player
     */
    public void setPlayer(com.example.jtorrent.player.PlayerService player) {
        this.player = player;
    }

    /** Play the selected file (the biggest playable one if none is selected) in the player window. */
    private void playSelected() {
        TorrentFile torrentFile = session == null ? null : session.getTorrentFile();
        if (player == null || torrentFile == null) {
            PlayerWindow.showError(null, "The file list of this download has not arrived yet.");
            return;
        }
        int selected = fileTable.getSelectionModel().getSelectedIndex();
        int index = selected >= 0 ? selected : StreamActionPresenter.largestFile(torrentFile);
        String hash = torrentFile.infoHashHex();
        PlayerWindow window = new PlayerWindow(player);
        window.show();
        Thread.ofVirtual().name("player-start").start(() -> {
            try {
                player.play(hash, index, 0);
            } catch (com.example.jtorrent.player.PlayerException ex) {
                Platform.runLater(() -> PlayerWindow.showError(window.stage(), ex.getMessage()));
            }
        });
    }

    /** Start streaming the selected file (the largest one if none is selected) and put its URL on the clipboard. */
    private void streamSelected() {
        TorrentFile torrentFile = session == null ? null : session.getTorrentFile();
        int selected = fileTable.getSelectionModel().getSelectedIndex();
        int index = selected >= 0 ? selected : torrentFile == null ? 0 : StreamActionPresenter.largestFile(torrentFile);
        StreamingManager streaming = null;
        String streamError = null;
        try {
            streaming = streamingProvider == null ? null : streamingProvider.get();
        } catch (Exception ex) {
            streamError = "The stream server could not start: " + ex.getMessage();
        }
        int port = streaming == null ? -1 : streaming.getPort();
        StreamActionPresenter.Outcome outcome = streamError != null
                ? new StreamActionPresenter.Outcome(false, streamError, null)
                : StreamActionPresenter.describe(torrentFile, index, port);
        if (outcome.ok()) {
            try {
                streaming.startStreaming(session, index);
            } catch (IllegalStateException ex) {
                outcome = new StreamActionPresenter.Outcome(false, ex.getMessage(), null);
            }
        }
        if (outcome.ok()) {
            javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
            content.putString(outcome.url());
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
        }
        Alert alert = new Alert(outcome.ok() ? Alert.AlertType.INFORMATION : Alert.AlertType.WARNING);
        alert.setTitle("Stream");
        alert.setHeaderText(outcome.ok() ? "Stream URL copied to the clipboard" : "Cannot stream");
        alert.setContentText(outcome.message());
        alert.show();
    }

    public void setSession(TorrentSession session) {
        this.session = session;
        this.filesLoaded = false;
        updateFileList();
    }

    private void updateFileList() {
        Platform.runLater(() -> {
            if (session == null) {
                files.clear();
                filesLoaded = false;
                return;
            }

            TorrentFile torrentFile = session.getTorrentFile();
            if (torrentFile == null) {
                // Metadata not yet loaded (magnet link)
                return;
            }

            List<FileEntry> fileEntries = torrentFile.files();
            List<String> paths = new java.util.ArrayList<>();
            List<Long> sizes = new java.util.ArrayList<>();
            if (fileEntries == null || fileEntries.isEmpty()) {
                paths.add(torrentFile.name());
                sizes.add(torrentFile.totalLength());
            } else {
                for (FileEntry entry : fileEntries) {
                    paths.add(String.join("/", entry.path()));
                    sizes.add(entry.length());
                }
            }
            java.util.List<com.example.jtorrent.gui.presenter.FileProgressPresenter.FileProgress> progress =
                    com.example.jtorrent.gui.presenter.FileProgressPresenter.compute(paths, sizes,
                            torrentFile.pieceLength(), session.getCompletedPiecesSnapshot());

            if (!filesLoaded || files.size() != progress.size()) {
                files.clear();
                for (int i = 0; i < progress.size(); i++) {
                    files.add(new FileInfo(progress.get(i).path(), formatSize(progress.get(i).size()),
                            progress.get(i).progress(), priorityLabel(i)));
                }
                filesLoaded = true;
                return;
            }
            for (int i = 0; i < progress.size(); i++) {
                files.get(i).progressProperty().set(progress.get(i).progress());
                files.get(i).priorityProperty().set(priorityLabel(i));
            }
        });
    }

    private String priorityLabel(int fileIndex) {
        return com.example.jtorrent.gui.presenter.PropertiesPresenter.label(session.getFilePriority(fileIndex));
    }

    /**
     * Start auto-refresh timer to check for metadata availability.
     */
    private void startAutoRefresh() {
        refreshTimeline = new Timeline(new KeyFrame(Duration.seconds(2), e -> {
            if (session != null) {
                updateFileList();
            }
        }));
        refreshTimeline.setCycleCount(Timeline.INDEFINITE);
        refreshTimeline.play();
    }

    /**
     * Stop auto-refresh timer.
     */
    public void stopAutoRefresh() {
        if (refreshTimeline != null) {
            refreshTimeline.stop();
        }
    }

    private String formatSize(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format("%.2f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024)
            return String.format("%.2f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    public static class FileInfo {
        private final SimpleStringProperty name;
        private final SimpleStringProperty size;
        private final SimpleDoubleProperty progress;
        private final SimpleStringProperty priority;

        public FileInfo(String name, String size, double progress, String priority) {
            this.name = new SimpleStringProperty(name);
            this.size = new SimpleStringProperty(size);
            this.progress = new SimpleDoubleProperty(progress);
            this.priority = new SimpleStringProperty(priority);
        }

        public SimpleStringProperty nameProperty() {
            return name;
        }

        public SimpleStringProperty sizeProperty() {
            return size;
        }

        public SimpleDoubleProperty progressProperty() {
            return progress;
        }

        public SimpleStringProperty priorityProperty() {
            return priority;
        }
    }
}
