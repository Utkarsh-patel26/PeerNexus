package com.example.jtorrent.gui.components;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.gui.presenter.TrackerRowPresenter;
import com.example.jtorrent.gui.presenter.TrackerRowPresenter.Row;
import java.util.ArrayList;
import java.util.List;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.util.Duration;

/** The Trackers tab: every tracker of the selected torrent with what it last answered, refreshed every two seconds. */
public class TrackerListPanel extends BorderPane {

    private final TableView<Row> table = new TableView<>();
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private TorrentSession session;
    private Timeline refreshTimeline;

    public TrackerListPanel() {
        @SuppressWarnings("deprecation")
        var policy = TableView.CONSTRAINED_RESIZE_POLICY;
        table.setColumnResizePolicy(policy);
        table.getColumns().add(column("Tracker URL", 300, Row::url));
        table.getColumns().add(column("Status", 110, Row::status));
        table.getColumns().add(column("Seeders", 70, Row::seeders));
        table.getColumns().add(column("Leechers", 70, Row::leechers));
        table.getColumns().add(column("Peers", 70, Row::peers));
        table.getColumns().add(column("Last announce", 110, Row::lastAnnounce));
        table.getColumns().add(column("Message", 220, Row::message));
        table.setItems(rows);
        setCenter(table);
        setPadding(new Insets(10));
        refreshTimeline = new Timeline(new KeyFrame(Duration.seconds(2), e -> refresh()));
        refreshTimeline.setCycleCount(Timeline.INDEFINITE);
        refreshTimeline.play();
    }

    private static TableColumn<Row, String> column(String title, double width,
            java.util.function.Function<Row, String> value) {
        TableColumn<Row, String> column = new TableColumn<>(title);
        column.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        return column;
    }

    /**
     * Show the trackers of a torrent.
     *
     * @param session the selected torrent, or null for none
     */
    public void setSession(TorrentSession session) {
        this.session = session;
        refresh();
    }

    /** Rebuild the rows from the session's current tracker statuses. */
    public void refresh() {
        TorrentSession current = session;
        if (current == null) {
            rows.clear();
            return;
        }
        long now = System.currentTimeMillis();
        List<Row> fresh = new ArrayList<>();
        current.getTrackerStatuses().forEach(status -> fresh.add(TrackerRowPresenter.row(status, now)));
        rows.setAll(fresh);
    }

    /** Stop the periodic refresh (when the window closes). */
    public void stopAutoRefresh() {
        refreshTimeline.stop();
    }
}
