package com.example.jtorrent.gui.components;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.gui.presenter.PropertiesPresenter;
import com.example.jtorrent.storage.FilePriority;
import com.example.jtorrent.parser.TorrentFile;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Comprehensive information panel for a torrent with 5 tabs:
 * 1. General - Basic torrent info
 * 2. Files - File tree with selective download
 * 3. Trackers - Tracker list with status
 * 4. Peers - Peer list panel
 * 5. Piece Map - Visual representation of downloaded pieces
 */
public class TorrentInfoPanel extends TabPane {

    private final TorrentSession session;
    private PeerListPanel peerListPanel;

    /**
     * Constructor for TorrentInfoPanel.
     *
     * @param session the torrent session
     */
    public TorrentInfoPanel(TorrentSession session) {
        this.session = session;
        initializeTabs();
        setTabClosingPolicy(TabClosingPolicy.UNAVAILABLE);
    }

    /**
     * Initialize all tabs.
     */
    private void initializeTabs() {
        getTabs().addAll(
                createGeneralTab(),
                createFilesTab(),
                createTrackersTab(),
                createPeersTab(),
                createPieceMapTab());
    }

    /**
     * Tab 1: General Information
     */
    private Tab createGeneralTab() {
        Tab tab = new Tab("General");
        VBox content = new VBox(10);
        content.setPadding(new Insets(10));

        PropertiesPresenter.Properties p = PropertiesPresenter.describe(session);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(10));
        int row = 0;
        row = addRow(grid, row, "Name:", p.name());
        row = addRow(grid, row, "Info Hash:", p.infoHash());
        row = addRow(grid, row, "Total Size:", formatSize(p.totalSize()));
        row = addRow(grid, row, "Piece Length:", formatSize(p.pieceLength()));
        row = addRow(grid, row, "Piece Count:", String.valueOf(p.pieceCount()));
        row = addRow(grid, row, "Save Path:", p.savePath());
        row = addRow(grid, row, "Share Ratio:", String.format("%.2f", p.ratio()));
        if (p.created() != null) {
            row = addRow(grid, row, "Creation Date:", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                    .format(Date.from(p.created())));
        }
        if (!p.createdBy().isEmpty()) {
            row = addRow(grid, row, "Created By:", p.createdBy());
        }
        if (!p.comment().isEmpty()) {
            grid.add(new Label("Comment:"), 0, row);
            TextArea commentArea = new TextArea(p.comment());
            commentArea.setWrapText(true);
            commentArea.setPrefRowCount(3);
            commentArea.setEditable(false);
            grid.add(commentArea, 1, row++);
        }
        addRow(grid, row, "Private:", p.isPrivate() ? "Yes" : "No");

        content.getChildren().add(grid);
        tab.setContent(content);
        return tab;
    }

    private static int addRow(GridPane grid, int row, String label, String value) {
        grid.add(new Label(label), 0, row);
        Label valueLabel = new Label(value);
        valueLabel.setWrapText(true);
        grid.add(valueLabel, 1, row);
        return row + 1;
    }

    /**
     * Tab 2: Files, each with a priority the user can change (Skip never downloads the file).
     */
    private Tab createFilesTab() {
        Tab tab = new Tab("Files");
        BorderPane content = new BorderPane();
        content.setPadding(new Insets(10));

        PropertiesPresenter.Properties p = PropertiesPresenter.describe(session);
        TableView<PropertiesPresenter.FileRow> table = new TableView<>();

        TableColumn<PropertiesPresenter.FileRow, String> nameCol = new TableColumn<>("File");
        nameCol.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue().path()));
        nameCol.setPrefWidth(380);

        TableColumn<PropertiesPresenter.FileRow, String> sizeCol = new TableColumn<>("Size");
        sizeCol.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(
                formatSize(c.getValue().size())));
        sizeCol.setPrefWidth(100);

        TableColumn<PropertiesPresenter.FileRow, FilePriority> priorityCol = new TableColumn<>("Priority");
        priorityCol.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(
                session.getFilePriority(c.getValue().index())));
        priorityCol.setCellFactory(col -> new PriorityCell());
        priorityCol.setPrefWidth(120);

        table.getColumns().addAll(List.of(nameCol, sizeCol, priorityCol));
        table.getItems().addAll(p.files());

        Label info = new Label("Skipped files are not downloaded; pieces shared with a wanted file are still fetched.");
        info.setStyle("-fx-font-style: italic; -fx-text-fill: gray;");
        content.setCenter(new VBox(10, info, table));
        tab.setContent(content);
        return tab;
    }

    /** A combo box in the priority column that changes the session's file priority. */
    private final class PriorityCell extends TableCell<PropertiesPresenter.FileRow, FilePriority> {
        private final ComboBox<FilePriority> combo = new ComboBox<>();

        PriorityCell() {
            combo.getItems().addAll(FilePriority.values());
            combo.setConverter(new javafx.util.StringConverter<>() {
                @Override
                public String toString(FilePriority priority) {
                    return priority == null ? "" : PropertiesPresenter.label(priority);
                }

                @Override
                public FilePriority fromString(String text) {
                    return null;
                }
            });
            combo.setOnAction(e -> {
                PropertiesPresenter.FileRow row = getTableRow() == null ? null : getTableRow().getItem();
                if (row != null && combo.getValue() != null && combo.getValue() != session.getFilePriority(row.index())) {
                    session.setFilePriority(row.index(), combo.getValue());
                }
            });
        }

        @Override
        protected void updateItem(FilePriority priority, boolean empty) {
            super.updateItem(priority, empty);
            if (empty || priority == null) {
                setGraphic(null);
            } else {
                combo.setValue(priority);
                setGraphic(combo);
            }
        }
    }

    /**
     * Tab 3: Trackers announced to by this torrent.
     */
    private Tab createTrackersTab() {
        Tab tab = new Tab("Trackers");
        BorderPane content = new BorderPane();
        content.setPadding(new Insets(10));

        TableView<String> trackerTable = new TableView<>();
        TableColumn<String, String> urlCol = new TableColumn<>("URL");
        urlCol.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue()));
        urlCol.setPrefWidth(560);
        trackerTable.getColumns().add(urlCol);
        trackerTable.getItems().addAll(PropertiesPresenter.describe(session).trackers());

        content.setCenter(trackerTable);
        tab.setContent(content);
        return tab;
    }

    /**
     * Tab 4: Peers
     */
    private Tab createPeersTab() {
        Tab tab = new Tab("Peers");

        // Create peer list panel (reuse component from Phase 2.1.3)
        // Note: You'll need to get the active peers list from session
        peerListPanel = new PeerListPanel();

        tab.setContent(peerListPanel);
        return tab;
    }

    /**
     * Tab 5: Piece Map
     */
    private Tab createPieceMapTab() {
        Tab tab = new Tab("Piece Map");
        BorderPane content = new BorderPane();
        content.setPadding(new Insets(10));

        TorrentFile torrentFile = session.getTorrentFile();
        int numPieces = torrentFile != null ? torrentFile.pieceCount() : 0;
        java.util.BitSet completed = session.getCompletedPiecesSnapshot();

        // Create canvas for piece visualization
        Canvas canvas = new Canvas(600, 400);
        GraphicsContext gc = canvas.getGraphicsContext2D();

        // Calculate grid dimensions
        int cols = Math.max(1, (int) Math.ceil(Math.sqrt(numPieces)));
        int rows = Math.max(1, (int) Math.ceil((double) numPieces / cols));
        double cellWidth = canvas.getWidth() / cols;
        double cellHeight = canvas.getHeight() / rows;

        // Draw piece grid
        for (int i = 0; i < numPieces; i++) {
            int row = i / cols;
            int col = i % cols;
            double x = col * cellWidth;
            double y = row * cellHeight;

            gc.setFill(completed.get(i) ? Color.GREEN : Color.LIGHTGRAY);
            gc.fillRect(x, y, cellWidth - 1, cellHeight - 1);
        }

        // Legend
        GridPane legend = new GridPane();
        legend.setHgap(10);
        legend.setVgap(5);
        legend.setPadding(new Insets(10));

        Canvas legendDownloaded = new Canvas(20, 20);
        legendDownloaded.getGraphicsContext2D().setFill(Color.GREEN);
        legendDownloaded.getGraphicsContext2D().fillRect(0, 0, 20, 20);

        Canvas legendDownloading = new Canvas(20, 20);
        legendDownloading.getGraphicsContext2D().setFill(Color.YELLOW);
        legendDownloading.getGraphicsContext2D().fillRect(0, 0, 20, 20);

        Canvas legendMissing = new Canvas(20, 20);
        legendMissing.getGraphicsContext2D().setFill(Color.LIGHTGRAY);
        legendMissing.getGraphicsContext2D().fillRect(0, 0, 20, 20);

        legend.add(legendDownloaded, 0, 0);
        legend.add(new Label("Downloaded"), 1, 0);
        legend.add(legendDownloading, 0, 1);
        legend.add(new Label("Downloading"), 1, 1);
        legend.add(legendMissing, 0, 2);
        legend.add(new Label("Missing"), 1, 2);

        VBox wrapper = new VBox(10, canvas, legend);
        content.setCenter(wrapper);

        tab.setContent(content);
        return tab;
    }

    /**
     * Helper: Convert bytes to hex string.
     */
    @SuppressWarnings("unused") // Reserved for future use
    private String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Helper: Format size in human-readable format.
     */
    private String formatSize(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format("%.2f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024)
            return String.format("%.2f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    /**
     * Clean up resources.
     */
    public void cleanup() {
        if (peerListPanel != null) {
            peerListPanel.stopAutoRefresh();
        }
    }
}
