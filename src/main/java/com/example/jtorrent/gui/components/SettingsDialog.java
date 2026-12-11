package com.example.jtorrent.gui.components;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.gui.presenter.SettingsPresenter;
import com.example.jtorrent.logging.Logger;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

/**
 * Settings dialog with tabs for Network, Bandwidth, DHT, Downloads, and
 * Advanced settings.
 * Allows users to configure all application settings with validation.
 */
public class SettingsDialog extends Stage {

    private static final Logger logger = Logger.getLogger(SettingsDialog.class);

    private final AppServices services;
    private final SettingsPresenter presenter;

    // Network Tab
    private TextField portField;
    private TextField maxPeersField;
    private TextField connectionTimeoutField;
    private CheckBox enableUpnpCheckBox;

    // Bandwidth Tab
    private TextField maxUploadField;
    private TextField maxDownloadField;
    private TextField uploadSlotsField;

    // DHT Tab
    private CheckBox enableDhtCheckBox;
    private TextField dhtPortField;
    private TextArea bootstrapNodesArea;

    // Downloads Tab
    private TextField downloadDirField;
    private TextField stateDirField;
    private CheckBox autoStartCheckBox;
    private CheckBox closeToTrayCheckBox;
    private TextField maxActiveDownloadsField;
    private TextField maxActiveSeedsField;
    private TextField maxActiveTorrentsField;
    private CheckBox seedAfterCompleteCheckBox;

    // Advanced Tab
    private ComboBox<String> logLevelCombo;
    private TextField logFileField;
    private TextField pieceTimeoutField;
    private TextField requestQueueSizeField;

    private boolean configChanged = false;

    private TextField streamPortField;
    private ComboBox<String> encryptionCombo;

    public SettingsDialog(Stage owner, AppServices services) {
        this.services = services;
        this.presenter = new SettingsPresenter(services);

        initModality(Modality.APPLICATION_MODAL);
        initOwner(owner);
        setTitle("Settings");
        setResizable(true);
        setMinWidth(700);
        setMinHeight(550);

        // Create main layout
        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));

        // Create tab pane
        TabPane tabPane = new TabPane();
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        // Add tabs
        tabPane.getTabs().addAll(
                createNetworkTab(),
                createBandwidthTab(),
                createDhtTab(),
                createDownloadsTab(),
                createAdvancedTab());

        root.setCenter(tabPane);

        // Create button bar
        HBox buttonBar = new HBox(10);
        buttonBar.setAlignment(Pos.CENTER_RIGHT);
        buttonBar.setPadding(new Insets(10, 0, 0, 0));

        Button applyButton = new Button("Apply");
        Button okButton = new Button("OK");
        Button cancelButton = new Button("Cancel");

        applyButton.setOnAction(e -> applySettings());
        okButton.setOnAction(e -> {
            if (applySettings()) {
                close();
            }
        });
        cancelButton.setOnAction(e -> close());

        buttonBar.getChildren().addAll(applyButton, okButton, cancelButton);
        root.setBottom(buttonBar);

        Scene scene = new Scene(root, 700, 550);
        setScene(scene);

        // Load current settings
        loadSettings();
    }

    /**
     * Creates the Network tab.
     */
    private Tab createNetworkTab() {
        Tab tab = new Tab("Network");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        int row = 0;

        // Listen Port
        Label portLabel = new Label("Listen Port:");
        portField = new TextField();
        portField.setPromptText("6881");
        grid.add(portLabel, 0, row);
        grid.add(portField, 1, row);
        grid.add(new Label("Port for incoming connections (1024-65535)"), 2, row);
        row++;

        // Max Peers
        Label maxPeersLabel = new Label("Max Peers:");
        maxPeersField = new TextField();
        maxPeersField.setPromptText("200");
        grid.add(maxPeersLabel, 0, row);
        grid.add(maxPeersField, 1, row);
        grid.add(new Label("Maximum number of connected peers"), 2, row);
        row++;

        // Connection Timeout
        Label timeoutLabel = new Label("Connection Timeout:");
        connectionTimeoutField = new TextField();
        connectionTimeoutField.setPromptText("30");
        grid.add(timeoutLabel, 0, row);
        grid.add(connectionTimeoutField, 1, row);
        grid.add(new Label("Timeout in seconds for peer connections"), 2, row);
        row++;

        // Stream port
        Label streamLabel = new Label("Stream Port:");
        streamPortField = new TextField();
        streamPortField.setPromptText("8082");
        grid.add(streamLabel, 0, row);
        grid.add(streamPortField, 1, row);
        grid.add(new Label("Local port media players connect to (0 = any free port)"), 2, row);
        row++;

        // Encryption
        encryptionCombo = new ComboBox<>();
        encryptionCombo.getItems().addAll("disabled", "enabled", "forced");
        grid.add(new Label("Encryption:"), 0, row);
        grid.add(encryptionCombo, 1, row);
        grid.add(new Label("enabled = prefer encrypted, fall back to plaintext; forced = encrypted peers only"),
                2, row);
        row++;

        // Enable UPnP
        enableUpnpCheckBox = new CheckBox("Enable UPnP/NAT-PMP");
        grid.add(enableUpnpCheckBox, 0, row, 3, 1);
        row++;

        Label upnpNote = new Label("Opens the listen port and the DHT port on the router (UPnP, then NAT-PMP, then PCP).");
        upnpNote.setStyle("-fx-font-style: italic; -fx-text-fill: gray;");
        grid.add(upnpNote, 0, row, 3, 1);
        row++;

        // IP blocklist (P2P plaintext or eMule .dat)
        Button importBlocklistButton = new Button("Import blocklist...");
        Label blocklistStatus = new Label(services.config().getBlocklistPath().isEmpty()
                ? "No blocklist imported" : "Blocklist: " + services.config().getBlocklistPath());
        importBlocklistButton.setOnAction(e -> importBlocklist(blocklistStatus));
        grid.add(importBlocklistButton, 0, row);
        grid.add(blocklistStatus, 1, row, 2, 1);

        tab.setContent(grid);
        return tab;
    }

    /** Let the user pick a blocklist and load it into the shared ban list (the path is kept in the settings). */
    private void importBlocklist(Label status) {
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Import IP blocklist");
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(
                "Blocklists (P2P plaintext, eMule .dat)", "*.txt", "*.dat", "*.p2p", "*.*"));
        File chosen = chooser.showOpenDialog(this);
        var importer = new com.example.jtorrent.gui.presenter.BlocklistPresenter(services::importBlocklist);
        var outcome = importer.importFrom(chosen);
        status.setText(outcome.message());
        if (outcome.ok()) {
            configChanged = true;
        }
    }

    /**
     * Creates the Bandwidth tab.
     */
    private Tab createBandwidthTab() {
        Tab tab = new Tab("Bandwidth");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        int row = 0;

        // Max Upload Rate
        Label uploadLabel = new Label("Max Upload Rate:");
        maxUploadField = new TextField();
        maxUploadField.setPromptText("0 = unlimited");
        grid.add(uploadLabel, 0, row);
        grid.add(maxUploadField, 1, row);
        grid.add(new Label("KB/s (0 = unlimited)"), 2, row);
        row++;

        // Max Download Rate
        Label downloadLabel = new Label("Max Download Rate:");
        maxDownloadField = new TextField();
        maxDownloadField.setPromptText("0 = unlimited");
        grid.add(downloadLabel, 0, row);
        grid.add(maxDownloadField, 1, row);
        grid.add(new Label("KB/s (0 = unlimited)"), 2, row);
        row++;

        // Upload Slots
        Label slotsLabel = new Label("Upload Slots:");
        uploadSlotsField = new TextField();
        uploadSlotsField.setPromptText("4");
        grid.add(slotsLabel, 0, row);
        grid.add(uploadSlotsField, 1, row);
        grid.add(new Label("Number of concurrent uploads"), 2, row);
        row++;

        // Spacer
        Region spacer = new Region();
        spacer.setPrefHeight(20);
        grid.add(spacer, 0, row, 3, 1);
        row++;

        // Info text
        Label infoLabel = new Label(
                "Bandwidth limiting is active. Changes take effect immediately.");
        infoLabel.setStyle("-fx-font-style: italic;");
        infoLabel.setWrapText(true);
        grid.add(infoLabel, 0, row, 3, 1);

        tab.setContent(grid);
        return tab;
    }

    /**
     * Creates the DHT tab.
     */
    private Tab createDhtTab() {
        Tab tab = new Tab("DHT");

        VBox vbox = new VBox(10);
        vbox.setPadding(new Insets(20));

        // Enable DHT
        enableDhtCheckBox = new CheckBox("Enable DHT (Distributed Hash Table)");

        // DHT Port
        HBox portBox = new HBox(10);
        Label portLabel = new Label("DHT Port:");
        dhtPortField = new TextField();
        dhtPortField.setPromptText("6881");
        dhtPortField.setPrefWidth(100);
        Label portNote = new Label("(Usually same as listen port)");
        portNote.setStyle("-fx-text-fill: gray;");
        portBox.getChildren().addAll(portLabel, dhtPortField, portNote);

        // Bootstrap Nodes
        Label bootstrapLabel = new Label("Bootstrap Nodes (one per line):");
        bootstrapNodesArea = new TextArea();
        bootstrapNodesArea.setPrefRowCount(8);
        bootstrapNodesArea.setPromptText("router.bittorrent.com:6881\ndht.transmissionbt.com:6881");

        Label infoLabel = new Label(
                "DHT allows finding peers without trackers. " +
                        "Bootstrap nodes are used to join the DHT network.");
        infoLabel.setWrapText(true);
        infoLabel.setStyle("-fx-font-style: italic;");

        vbox.getChildren().addAll(
                enableDhtCheckBox,
                portBox,
                new Separator(),
                bootstrapLabel,
                bootstrapNodesArea,
                infoLabel);

        tab.setContent(vbox);
        return tab;
    }

    /**
     * Creates the Downloads tab.
     */
    private Tab createDownloadsTab() {
        Tab tab = new Tab("Downloads");

        VBox vbox = new VBox(10);
        vbox.setPadding(new Insets(20));

        // Download Directory
        HBox downloadDirBox = new HBox(10);
        Label downloadLabel = new Label("Download Directory:");
        downloadLabel.setPrefWidth(150);
        downloadDirField = new TextField();
        downloadDirField.setPrefWidth(300);
        Button browseDlButton = new Button("Browse...");
        browseDlButton.setOnAction(e -> browseDirectory(downloadDirField, "Select Download Directory"));
        downloadDirBox.getChildren().addAll(downloadLabel, downloadDirField, browseDlButton);

        // State Directory
        HBox stateDirBox = new HBox(10);
        Label stateLabel = new Label("State Directory:");
        stateLabel.setPrefWidth(150);
        stateDirField = new TextField();
        stateDirField.setPrefWidth(300);
        Button browseStateButton = new Button("Browse...");
        browseStateButton.setOnAction(e -> browseDirectory(stateDirField, "Select State Directory"));
        stateDirBox.getChildren().addAll(stateLabel, stateDirField, browseStateButton);

        // Options
        autoStartCheckBox = new CheckBox("Start downloads as soon as they are added");
        seedAfterCompleteCheckBox = new CheckBox("Continue seeding after download completes");
        closeToTrayCheckBox = new CheckBox("Closing the window keeps PeerNexus running in the system tray");

        vbox.getChildren().addAll(
                downloadDirBox,
                stateDirBox,
                new Separator(),
                autoStartCheckBox,
                seedAfterCompleteCheckBox,
                closeToTrayCheckBox);

        tab.setContent(vbox);
        return tab;
    }

    /**
     * Creates the Advanced tab.
     */
    private Tab createAdvancedTab() {
        Tab tab = new Tab("Advanced");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        int row = 0;

        // Log Level
        Label logLevelLabel = new Label("Log Level:");
        logLevelCombo = new ComboBox<>();
        logLevelCombo.getItems().addAll("TRACE", "DEBUG", "INFO", "WARN", "ERROR");
        grid.add(logLevelLabel, 0, row);
        grid.add(logLevelCombo, 1, row);
        row++;

        // Log File
        Label logFileLabel = new Label("Log File:");
        logFileField = new TextField();
        logFileField.setPromptText("logs/jtorrent.log");
        grid.add(logFileLabel, 0, row);
        grid.add(logFileField, 1, row);
        row++;

        // Piece Timeout
        Label pieceTimeoutLabel = new Label("Piece Timeout:");
        pieceTimeoutField = new TextField();
        pieceTimeoutField.setPromptText("30");
        grid.add(pieceTimeoutLabel, 0, row);
        grid.add(pieceTimeoutField, 1, row);
        grid.add(new Label("seconds"), 2, row);
        row++;

        // Request Queue Size
        Label queueSizeLabel = new Label("Request Queue Size:");
        requestQueueSizeField = new TextField();
        requestQueueSizeField.setPromptText("50");
        grid.add(queueSizeLabel, 0, row);
        grid.add(requestQueueSizeField, 1, row);
        grid.add(new Label("max pending requests"), 2, row);
        row++;

        for (Object[] entry : new Object[][] { { "Active downloads:", 0 }, { "Active seeds:", 1 },
            { "Active torrents:", 2 } }) {
            TextField field = new TextField();
            field.setPromptText("0");
            switch ((int) entry[1]) {
                case 0 -> maxActiveDownloadsField = field;
                case 1 -> maxActiveSeedsField = field;
                default -> maxActiveTorrentsField = field;
            }
            grid.add(new Label((String) entry[0]), 0, row);
            grid.add(field, 1, row);
            grid.add(new Label("0 = no limit; the rest wait in the queue"), 2, row);
            row++;
        }

        // Warning
        Region spacer = new Region();
        spacer.setPrefHeight(20);
        grid.add(spacer, 0, row, 3, 1);
        row++;

        Label warningLabel = new Label(
                "⚠ Changing these settings may affect performance. " +
                        "Use default values unless you know what you're doing.");
        warningLabel.setWrapText(true);
        warningLabel.setStyle("-fx-font-style: italic; -fx-text-fill: #d9534f;");
        grid.add(warningLabel, 0, row, 3, 1);

        tab.setContent(grid);
        return tab;
    }

    /**
     * Loads current settings from the shared configuration into the UI fields.
     */
    private void loadSettings() {
        SettingsPresenter.Form form = presenter.load();
        portField.setText(form.port());
        maxPeersField.setText(form.maxPeers());
        connectionTimeoutField.setText(form.connectionTimeoutSeconds());
        enableUpnpCheckBox.setSelected(form.upnpEnabled());
        streamPortField.setText(form.streamPort());
        encryptionCombo.setValue(form.encryption());
        maxUploadField.setText(form.maxUploadKBps());
        maxDownloadField.setText(form.maxDownloadKBps());
        uploadSlotsField.setText(form.uploadSlots());
        enableDhtCheckBox.setSelected(form.dhtEnabled());
        dhtPortField.setText(form.dhtPort());
        bootstrapNodesArea.setText(form.bootstrapNodes());
        downloadDirField.setText(form.downloadDirectory());
        stateDirField.setText(form.stateDirectory());
        autoStartCheckBox.setSelected(form.autoStart());
        seedAfterCompleteCheckBox.setSelected(form.seedAfterComplete());
        closeToTrayCheckBox.setSelected(form.closeToTray());
        logLevelCombo.setValue(form.logLevel());
        logFileField.setText(form.logFile());
        pieceTimeoutField.setText(form.pieceTimeoutSeconds());
        requestQueueSizeField.setText(form.requestQueueSize());
        maxActiveDownloadsField.setText(form.maxActiveDownloads());
        maxActiveSeedsField.setText(form.maxActiveSeeds());
        maxActiveTorrentsField.setText(form.maxActiveTorrents());
    }

    /**
     * Validates the fields; if all are valid the settings are saved, applied to the running application and stored.
     */
    private boolean applySettings() {
        SettingsPresenter.Form form = new SettingsPresenter.Form(portField.getText(), maxPeersField.getText(),
                connectionTimeoutField.getText(), enableUpnpCheckBox.isSelected(), maxUploadField.getText(),
                maxDownloadField.getText(), uploadSlotsField.getText(), enableDhtCheckBox.isSelected(),
                dhtPortField.getText(), bootstrapNodesArea.getText(), downloadDirField.getText(),
                stateDirField.getText(), autoStartCheckBox.isSelected(), seedAfterCompleteCheckBox.isSelected(),
                logLevelCombo.getValue(), logFileField.getText(), pieceTimeoutField.getText(),
                requestQueueSizeField.getText(), streamPortField.getText(), encryptionCombo.getValue(),
                closeToTrayCheckBox.isSelected(), maxActiveDownloadsField.getText(), maxActiveSeedsField.getText(),
                maxActiveTorrentsField.getText());
        SettingsPresenter.Result result = presenter.apply(form);
        if (!result.ok()) {
            String details = String.join("\n", result.errors().values());
            showError("Settings not applied", details.isEmpty() ? result.message() : details);
            return false;
        }
        configChanged = true;
        showInfo("Settings Applied", result.message());
        logger.info("Settings applied and saved");
        return true;
    }

    /**
     * Opens directory chooser dialog.
     */
    private void browseDirectory(TextField textField, String title) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(title);

        String currentPath = textField.getText();
        if (currentPath != null && !currentPath.isEmpty()) {
            File currentDir = new File(currentPath);
            if (currentDir.exists() && currentDir.isDirectory()) {
                chooser.setInitialDirectory(currentDir);
            }
        }

        File selectedDir = chooser.showDialog(this);
        if (selectedDir != null) {
            textField.setText(selectedDir.getAbsolutePath());
        }
    }

    /**
     * Shows information alert.
     */
    private void showInfo(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    /**
     * Shows error alert.
     */
    private void showError(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    /**
     * Returns whether config was changed.
     */
    public boolean isConfigChanged() {
        return configChanged;
    }
}
