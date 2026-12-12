package com.example.jtorrent.core;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.logging.LoggingSettings;
import com.example.jtorrent.streaming.StreamingManager;
import java.io.IOException;
import java.nio.file.Path;

/**
 * What the desktop app shares between all its windows and downloads: the one {@link Config} (loaded once, from the file
 * the settings dialog saves to), the one {@link TorrentSessionManager} (with the global bandwidth limiter, connection
 * budget and ban list) that owns every session. It holds no JavaFX types so it can be tested without a scene.
 */
public final class AppServices {

  private final ConfigStore store;
  private final Config config;
  private final TorrentSessionManager sessions;
  private StreamingManager streaming;
  private com.example.jtorrent.share.ShareService shares;
  private java.util.concurrent.ExecutorService shareExecutor;

  /**
   * Create the services around settings that are already loaded.
   *
   * @param store where changed settings are saved
   * @param config the settings in use
   * @return services
   */
  public static AppServices create(ConfigStore store, Config config) {
    return new AppServices(store, config);
  }

  private AppServices(ConfigStore store, Config config) {
    this.store = store;
    this.config = config;
    this.sessions = new TorrentSessionManager(config);
  }

  /**
   * Load the settings and create the shared session manager.
   *
   * @param configFile settings file; defaults are used only if it does not exist
   * @return services
   * @throws IOException if the file exists but cannot be read or parsed
   */
  public static AppServices open(Path configFile) throws IOException {
    return open(configFile, java.util.List.of());
  }

  /**
   * Open the services with command-line overrides applied to the loaded settings (for this run; they are saved only if
   * the user saves settings).
   *
   * @param configFile the config file
   * @param overrides the command-line options
   * @return services
   * @throws IOException if the config file exists but cannot be read
   */
  public static AppServices open(Path configFile, java.util.List<String> overrides) throws IOException {
    ConfigStore store = new ConfigStore(configFile);
    Config config = store.load();
    com.example.jtorrent.cli.LaunchOptions.apply(config, overrides);
    LoggingSettings.apply(config);
    AppServices services = new AppServices(store, config);
    // the application keeps its downloads between runs; services made by tests do not
    services.sessions.setDownloadList(new com.example.jtorrent.persistence.DownloadList(
        Path.of(config.getStateDirectory(), "downloads.json")));
    services.sessions.restoreDownloads();
    return services;
  }

  public ConfigStore store() {
    return store;
  }

  /**
   * The one configuration instance every GUI component and session uses.
   *
   * @return config
   */
  public Config config() {
    return config;
  }

  public TorrentSessionManager sessions() {
    return sessions;
  }

  /**
   * The service that makes shares of files and folders and serves them through the shared session manager.
   *
   * @return the share service
   */
  public synchronized com.example.jtorrent.share.ShareService shares() {
    if (shares == null) {
      shareExecutor = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "Share-Hashing");
        t.setDaemon(true);
        return t;
      });
      shares = new com.example.jtorrent.share.ShareService(sessions, config, PeriodicRunner.system(),
          java.time.Clock.systemUTC(), shareExecutor);
    }
    return shares;
  }

  /**
   * Add a torrent file or magnet link to the shared manager and start it.
   *
   * @param input path of a .torrent file or a magnet link
   * @param outputDir where the files are saved
   * @return the running session
   * @throws Exception if the input is invalid or the torrent is already in the list
   */
  public TorrentSession addDownload(String input, String outputDir) throws Exception {
    String hash = com.example.jtorrent.share.ShareLink.isShareLink(input)
        ? new com.example.jtorrent.share.ShareReceiver(sessions).add(input, java.nio.file.Path.of(outputDir), true)
        : sessions.addTorrent(input, outputDir);
    if (config.isAutoStart()) {
      sessions.startTorrent(hash);
    }
    return sessions.getSession(hash);
  }

  /**
   * Stop a download and take it out of the manager (so it can be added again).
   *
   * @param session a session created by {@link #addDownload}
   * @throws Exception if the session cannot be stopped
   */
  public void removeDownload(TorrentSession session) throws Exception {
    String hash = sessions.hashOf(session);
    if (hash != null) {
      sessions.removeTorrent(hash);
    } else if (session.isRunning()) {
      session.stop();
    }
  }

  /**
   * Peer actions for the peer list of one torrent: disconnect acts on that torrent, ban acts on all of them.
   *
   * @param session the torrent whose peers are shown
   * @return control for {@code PeerActionsPresenter}
   */
  public PeerControl peerControl(TorrentSession session) {
    return sessions.peerControl(session);
  }

  /**
   * Whether the stream server is listening.
   *
   * @return true while it accepts connections
   */
  public synchronized boolean isStreaming() {
    return streaming != null && streaming.getPort() > 0;
  }

  /**
   * The stream server for media players, started on the configured port the first time it is asked for.
   *
   * @return stream manager
   * @throws Exception if it cannot listen on the port
   */
  public synchronized StreamingManager streaming() throws Exception {
    if (streaming == null) {
      StreamingManager created = new StreamingManager(config.getStreamPort());
      created.start();
      streaming = created;
    }
    return streaming;
  }

  /**
   * Load a blocklist into the shared ban list and remember its path in the (saved) settings.
   *
   * @param file blocklist file
   * @return number of entries loaded
   */
  public int importBlocklist(java.io.File file) {
    int entries = sessions.importBlocklist(file);
    if (entries > 0) {
      try {
        store.save(config);
      } catch (IOException e) {
        throw new java.io.UncheckedIOException("Imported, but could not save the settings", e);
      }
    }
    return entries;
  }

  /** Make everything that is already running follow the shared configuration: logging, speed and connection limits. */
  public void applyRuntimeSettings() {
    LoggingSettings.apply(config);
    sessions.applyConfigLimits();
  }

  /**
   * Move the stream server to another port (nothing happens if it is not running or already listens there). If the new
   * port cannot be opened the old server keeps running and the exception is thrown.
   *
   * @param port new port; 0 picks a free one
   * @throws Exception if the port cannot be opened
   */
  public synchronized void restartStreaming(int port) throws Exception {
    if (streaming == null || (port != 0 && streaming.getPort() == port)) {
      return;
    }
    StreamingManager replacement = new StreamingManager(port);
    replacement.start();
    streaming.stop();
    streaming = replacement;
  }

  public synchronized void shutdown() {
    if (streaming != null) {
      streaming.stop();
    }
    if (shareExecutor != null) {
      shareExecutor.shutdownNow();
    }
    sessions.shutdown();
  }
}
