package com.example.jtorrent.gui.components;

import com.example.jtorrent.gui.presenter.SpeedHistory;
import java.util.function.LongSupplier;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.List;

/**
 * Real-time speed graph showing download and upload rates.
 * Features:
 * - Dual line chart (download = green, upload = blue)
 * - Circular buffer for history (configurable time range)
 * - Time range selector: 1min / 5min / 15min / 1hour
 * - Current / Average / Peak speed display
 * - Auto-refresh every second
 */
public class SpeedGraph extends BorderPane {

    private final LongSupplier downloadRate;
    private final LongSupplier uploadRate;
    private final SpeedHistory history = new SpeedHistory(60);
    private LineChart<Number, Number> chart;
    private XYChart.Series<Number, Number> downloadSeries;
    private XYChart.Series<Number, Number> uploadSeries;

    private Timeline updateTimeline;

    // Statistics labels
    private Label currentDownloadLabel;
    private Label currentUploadLabel;
    private Label avgDownloadLabel;
    private Label avgUploadLabel;
    private Label peakDownloadLabel;
    private Label peakUploadLabel;

    // Time range options
    private static final int RANGE_1MIN = 60;
    private static final int RANGE_5MIN = 300;
    private static final int RANGE_15MIN = 900;
    private static final int RANGE_1HOUR = 3600;

    /**
     * Create the graph.
     *
     * @param downloadRate current download rate in bytes per second (sampled once a second)
     * @param uploadRate current upload rate in bytes per second (sampled once a second)
     */
    public SpeedGraph(LongSupplier downloadRate, LongSupplier uploadRate) {
        this.downloadRate = downloadRate;
        this.uploadRate = uploadRate;
        initializeUI();
        startAutoUpdate();
    }

    /**
     * Initialize the UI components.
     */
    private void initializeUI() {
        setPadding(new Insets(10));

        // Top toolbar with controls
        HBox toolbar = createToolbar();
        setTop(toolbar);

        // Chart in center
        chart = createChart();
        setCenter(chart);

        // Statistics panel at bottom
        VBox statsPanel = createStatsPanel();
        setBottom(statsPanel);
    }

    /**
     * Create the toolbar with time range selector.
     */
    private HBox createToolbar() {
        HBox toolbar = new HBox(10);
        toolbar.setPadding(new Insets(5));
        toolbar.setAlignment(Pos.CENTER_LEFT);

        Label rangeLabel = new Label("Time Range:");
        ComboBox<String> rangeComboBox = new ComboBox<>();
        rangeComboBox.getItems().addAll("1 minute", "5 minutes", "15 minutes", "1 hour");
        rangeComboBox.setValue("1 minute");
        rangeComboBox.setOnAction(e -> {
            String selected = rangeComboBox.getValue();
            switch (selected) {
                case "1 minute":
                    setTimeRange(RANGE_1MIN);
                    break;
                case "5 minutes":
                    setTimeRange(RANGE_5MIN);
                    break;
                case "15 minutes":
                    setTimeRange(RANGE_15MIN);
                    break;
                case "1 hour":
                    setTimeRange(RANGE_1HOUR);
                    break;
            }
        });

        toolbar.getChildren().addAll(rangeLabel, rangeComboBox);
        return toolbar;
    }

    /**
     * Create the line chart.
     */
    private LineChart<Number, Number> createChart() {
        // X axis (time in seconds)
        NumberAxis xAxis = new NumberAxis();
        xAxis.setLabel("Time (seconds)");
        xAxis.setAutoRanging(false);
        xAxis.setLowerBound(0);
        xAxis.setUpperBound(60);
        xAxis.setTickUnit(10);

        // Y axis (speed in KB/s)
        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel("Speed (KB/s)");
        yAxis.setAutoRanging(true);

        // Create chart
        LineChart<Number, Number> lineChart = new LineChart<>(xAxis, yAxis);
        lineChart.setTitle("Transfer Speed");
        lineChart.setCreateSymbols(false);
        lineChart.setLegendVisible(true);
        lineChart.setAnimated(false); // Disable animation for smoother updates

        // Download series (green)
        downloadSeries = new XYChart.Series<>();
        downloadSeries.setName("Download");

        // Upload series (blue)
        uploadSeries = new XYChart.Series<>();
        uploadSeries.setName("Upload");

        lineChart.getData().addAll(List.of(downloadSeries, uploadSeries));

        // Apply CSS styles
        lineChart.lookup(".chart-series-line.series0").setStyle("-fx-stroke: #4CAF50; -fx-stroke-width: 2px;");
        lineChart.lookup(".chart-series-line.series1").setStyle("-fx-stroke: #2196F3; -fx-stroke-width: 2px;");

        return lineChart;
    }

    /**
     * Create the statistics panel.
     */
    private VBox createStatsPanel() {
        VBox statsPanel = new VBox(10);
        statsPanel.setPadding(new Insets(10));
        statsPanel.setStyle("-fx-background-color: #f5f5f5; -fx-border-color: #cccccc; -fx-border-width: 1px;");

        // Current speeds
        HBox currentBox = new HBox(20);
        currentBox.setAlignment(Pos.CENTER_LEFT);
        currentDownloadLabel = new Label("↓ Current: 0 KB/s");
        currentDownloadLabel.setStyle("-fx-text-fill: #4CAF50; -fx-font-weight: bold;");
        currentUploadLabel = new Label("↑ Current: 0 KB/s");
        currentUploadLabel.setStyle("-fx-text-fill: #2196F3; -fx-font-weight: bold;");
        currentBox.getChildren().addAll(currentDownloadLabel, currentUploadLabel);

        // Average speeds
        HBox avgBox = new HBox(20);
        avgBox.setAlignment(Pos.CENTER_LEFT);
        avgDownloadLabel = new Label("↓ Average: 0 KB/s");
        avgDownloadLabel.setStyle("-fx-text-fill: #4CAF50;");
        avgUploadLabel = new Label("↑ Average: 0 KB/s");
        avgUploadLabel.setStyle("-fx-text-fill: #2196F3;");
        avgBox.getChildren().addAll(avgDownloadLabel, avgUploadLabel);

        // Peak speeds
        HBox peakBox = new HBox(20);
        peakBox.setAlignment(Pos.CENTER_LEFT);
        peakDownloadLabel = new Label("↓ Peak: 0 KB/s");
        peakDownloadLabel.setStyle("-fx-text-fill: #4CAF50;");
        peakUploadLabel = new Label("↑ Peak: 0 KB/s");
        peakUploadLabel.setStyle("-fx-text-fill: #2196F3;");
        peakBox.getChildren().addAll(peakDownloadLabel, peakUploadLabel);

        statsPanel.getChildren().addAll(currentBox, avgBox, peakBox);
        return statsPanel;
    }

    /**
     * Set the time range for the graph.
     *
     * @param seconds number of seconds to display
     */
    private void setTimeRange(int seconds) {
        history.setWindowSeconds(seconds);

        // Update X axis bounds
        NumberAxis xAxis = (NumberAxis) chart.getXAxis();
        xAxis.setUpperBound(seconds);

        updateChart(history.downloadKBps(), history.uploadKBps());
    }

    /**
     * Start auto-update timer.
     */
    private void startAutoUpdate() {
        updateTimeline = new Timeline(new KeyFrame(Duration.seconds(1), e -> updateData()));
        updateTimeline.setCycleCount(Timeline.INDEFINITE);
        updateTimeline.play();
    }

    /**
     * Stop auto-update timer.
     */
    public void stopAutoUpdate() {
        if (updateTimeline != null) {
            updateTimeline.stop();
        }
    }

    /**
     * Take the current rates from the suppliers, add them to the history and refresh the chart.
     */
    private void updateData() {
        history.add(downloadRate.getAsLong(), uploadRate.getAsLong());
        double currentDownload = history.currentDownloadKBps();
        double currentUpload = history.currentUploadKBps();
        double avgDownload = history.averageDownloadKBps();
        double avgUpload = history.averageUploadKBps();
        double peakDownload = history.peakDownloadKBps();
        double peakUpload = history.peakUploadKBps();
        List<Double> downloadSamples = history.downloadKBps();
        List<Double> uploadSamples = history.uploadKBps();

        Platform.runLater(() -> {
            updateChart(downloadSamples, uploadSamples);
            currentDownloadLabel.setText(String.format("DOWN Current: %.2f KB/s", currentDownload));
            currentUploadLabel.setText(String.format("UP Current: %.2f KB/s", currentUpload));
            avgDownloadLabel.setText(String.format("DOWN Average: %.2f KB/s", avgDownload));
            avgUploadLabel.setText(String.format("UP Average: %.2f KB/s", avgUpload));
            peakDownloadLabel.setText(String.format("DOWN Peak: %.2f KB/s", peakDownload));
            peakUploadLabel.setText(String.format("UP Peak: %.2f KB/s", peakUpload));
        });
    }

    /**
     * Redraw the chart from the samples (oldest first, one per second).
     */
    private void updateChart(List<Double> downloadSamples, List<Double> uploadSamples) {
        downloadSeries.getData().clear();
        uploadSeries.getData().clear();
        for (int i = 0; i < downloadSamples.size(); i++) {
            downloadSeries.getData().add(new XYChart.Data<>(i, downloadSamples.get(i)));
        }
        for (int i = 0; i < uploadSamples.size(); i++) {
            uploadSeries.getData().add(new XYChart.Data<>(i, uploadSamples.get(i)));
        }
    }

    /**
     * Reset peak statistics.
     */
    public void resetPeaks() {
        history.resetPeaks();
    }

    /**
     * Clear all data.
     */
    public void clearData() {
        history.clear();
        Platform.runLater(() -> updateChart(List.of(), List.of()));
    }
}
