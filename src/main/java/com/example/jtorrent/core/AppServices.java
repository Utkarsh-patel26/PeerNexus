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
 * budget and ban list) that owns every session. It holds no toolkit types, so it can be tested on its own.
 */
public final class AppServices {

  private final ConfigStore store;
  private final Config config;
  private final TorrentSessionManager sessions;
  private StreamingManager streaming;
  private com.example.jtorrent.share.ShareService shares;
  private java.util.concurrent.ExecutorService shareExecutor;
  private volatile com.example.jtorrent.relay.HomeRelay homeRelay;
  private com.example.jtorrent.relay.NetworkWatcher networkWatcher;
  private com.example.jtorrent.share.RecordPublisher recordPublisher;
  private com.example.jtorrent.holepunch.PunchService punchService;
  private com.example.jtorrent.room.RelayRoomTransport roomTransport;
  private com.example.jtorrent.room.RoomService rooms;
  private com.example.jtorrent.watchparty.WatchPartyService watchParties;
  private com.example.jtorrent.watchparty.MovieService movies;
  private com.example.jtorrent.watchparty.SystemScheduler watchClock;
  private com.example.jtorrent.identity.NodeIdentity roomIdentity;
  private volatile com.example.jtorrent.relay.RelayClient guestRelay;
  private java.util.function.Supplier<java.util.List<java.net.InetAddress>> punchAddresses =
      com.example.jtorrent.holepunch.CandidateGatherer::interfaceAddresses;
  private volatile com.example.jtorrent.dht.DhtNode activeRecordDht;
  private boolean recordDhtRequested;
  private Thread recordRejoin;
  private java.util.function.Function<com.example.jtorrent.dht.DhtNode,
      com.example.jtorrent.share.RecordPublisher> publisherFactory;
  private java.util.function.Supplier<com.example.jtorrent.dht.DhtNode> recordDhtSource;
  private java.util.function.Supplier<java.util.Set<String>> networkAddresses =
      com.example.jtorrent.relay.NetworkWatcher::systemAddresses;
  private PeriodicRunner networkRunner = PeriodicRunner.system();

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
    this.sessions.setSenderPathsFactory(this::senderPathsFor);
  }

  /**
   * The paths to the sender of a link: through a relay of the link (or of the sender's DHT record) from the start, and
   * a direct connection punched in the background.
   */
  private com.example.jtorrent.share.SenderPaths senderPathsFor(com.example.jtorrent.share.ShareLink link) {
    java.util.List<com.example.jtorrent.relay.RelayEndpoint> relays =
        com.example.jtorrent.share.ShareReceiver.relaysOf(link);
    if (relays.isEmpty() && !config.isDhtEnabled()) {
      return null;
    }
    return com.example.jtorrent.share.SenderPaths.through(link.nodeId(), relays, senderLocator(), () -> {
      sessions.startListening();
      return punchService(relays);
    });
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
    services.restoreDownloads();
    return services;
  }

  /** Attach the active profile once, before accepting commands for a persistent application. */
  public void restoreDownloads() {
    sessions.setDownloadList(new com.example.jtorrent.persistence.DownloadList(
        Path.of(config.getStateDirectory(), "downloads.json")));
    sessions.restoreDownloads();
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
      startHomeRelay();
    }
    return shares;
  }

  /**
   * The connection to this node's home relay, once sharing has started and relays are configured.
   *
   * @return the manager, or empty when no relay is configured or sharing has not started
   */
  public synchronized java.util.Optional<com.example.jtorrent.relay.HomeRelay> homeRelay() {
    return java.util.Optional.ofNullable(homeRelay);
  }

  /** The service that opens direct connections through NATs, using the shared UDP port and the home relay's view of it. */
  private synchronized com.example.jtorrent.holepunch.PunchService punchService(
      java.util.List<com.example.jtorrent.relay.RelayEndpoint> endpoints) {
    if (punchService == null) {
      punchService = com.example.jtorrent.holepunch.PunchServices.create(config.getTransport(), sessions::udpPort,
          () -> config.getPort() > 0 ? config.getPort() : 6881, endpoints, punchAddresses);
    }
    return punchService;
  }

  /** Connect to the best configured relay so that links to this node's shares can reach it from the internet. */
  private void startHomeRelay() {
    if (homeRelay != null || config.getRelays().isEmpty()) {
      return;
    }
    java.util.List<com.example.jtorrent.relay.RelayEndpoint> endpoints = new java.util.ArrayList<>();
    for (String relay : config.getRelays()) {
      endpoints.add(com.example.jtorrent.relay.RelayEndpoint.parse(relay));
    }
    try {
      com.example.jtorrent.identity.NodeIdentity identity =
          new com.example.jtorrent.identity.IdentityStore(Path.of(config.getStateDirectory())).loadOrCreate();
      // A node that wants a direct connection asks for a session tagged as a punch: the two coordinate over it and the
      // connection that opens is served like any incoming one. Other requests are declined until the connection
      // ladder (N12) hands relayed sessions to torrent sessions.
      sessions.startListening(); // the port a punched connection arrives at, and the UDP port it is punched from
      com.example.jtorrent.holepunch.PunchService punch = punchService(endpoints);
      sessions.takeInboundFirst(punch::offerInbound);
      com.example.jtorrent.relay.RelayClient.Incoming roomIncoming = roomTransport().incoming();
      com.example.jtorrent.relay.RelayClient.Incoming declineAll = new com.example.jtorrent.relay.RelayClient.Incoming() {
        @Override
        public boolean accept(byte[] fromNodeId, byte[] tag) {
          return com.example.jtorrent.holepunch.RelayTags.isPunch(tag)
              || com.example.jtorrent.holepunch.RelayTags.isTransfer(tag) || roomIncoming.accept(fromNodeId, tag);
        }

        @Override
        public void opened(com.example.jtorrent.relay.RelaySession session, byte[] fromNodeId, byte[] tag) {
          if (com.example.jtorrent.room.RoomTransport.isRoomTag(tag)) {
            roomIncoming.opened(session, fromNodeId, tag);
            return;
          }
          if (com.example.jtorrent.holepunch.RelayTags.isTransfer(tag)) {
            // the session carries the transfer itself: served like any incoming connection (Noise, then BitTorrent)
            sessions.serveInbound(new com.example.jtorrent.net.RelaySocket(session, fromNodeId, null));
            return;
          }
          if (!com.example.jtorrent.holepunch.RelayTags.isPunch(tag)) {
            session.close();
            return;
          }
          Thread.ofVirtual().name("punch-respond").start(() -> {
            try {
              punch.respond(com.example.jtorrent.holepunch.PunchService.channel(session), java.time.Duration.ofSeconds(10))
                  .ifPresent(punched -> com.example.jtorrent.net.PunchedSockets.handOver(punched, sessions::serveInbound));
            } catch (IOException | InterruptedException e) {
              if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
              }
              // the other node gave up or the relay dropped; it is dialled through the relay instead
            } finally {
              session.close();
            }
          });
        }
      };
      publisherFactory = dht -> new com.example.jtorrent.share.RecordPublisher(dht, identity,
          () -> senderRecord(endpoints), PeriodicRunner.system(), System::currentTimeMillis);
      recordDhtRequested = true;
      refreshRecordDht();
      homeRelay = new com.example.jtorrent.relay.HomeRelay(endpoints, identity, declineAll,
          new com.example.jtorrent.relay.HomeRelay.Options().listener(
              new com.example.jtorrent.relay.HomeRelay.Listener() {
                @Override
                public void connected(com.example.jtorrent.relay.RelayEndpoint endpoint,
                    com.example.jtorrent.relay.RelayClient client) {
                  publishRecord();
                }

                @Override
                public void disconnected(com.example.jtorrent.relay.RelayEndpoint endpoint) {
                  // the next connection publishes the new home relay
                }
              }));
      homeRelay.start();
      networkWatcher = new com.example.jtorrent.relay.NetworkWatcher(networkAddresses, networkRunner, 5000,
          homeRelay::networkChanged);
      networkWatcher.start();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException("The node identity could not be read, so no relay was joined", e);
    }
  }

  private synchronized com.example.jtorrent.room.RelayRoomTransport roomTransport() {
    if (roomTransport == null) {
      try {
        roomIdentity = new com.example.jtorrent.identity.IdentityStore(Path.of(config.getStateDirectory()))
            .loadOrCreate();
      } catch (IOException e) {
        throw new java.io.UncheckedIOException("The node identity could not be read, so no room was opened", e);
      }
      roomTransport = new com.example.jtorrent.room.RelayRoomTransport(this::roomRelayClient, roomIdentity);
    }
    return roomTransport;
  }

  /** The connection rooms use: the home relay's, or the one made to a relay that an invitation names. */
  private com.example.jtorrent.relay.RelayClient roomRelayClient() {
    com.example.jtorrent.relay.HomeRelay home = homeRelay;
    if (home != null) {
      java.util.Optional<com.example.jtorrent.relay.RelayClient> client = home.client();
      if (client.isPresent() && client.get().isConnected()) {
        return client.get();
      }
    }
    return guestRelay;
  }

  /**
   * The rooms of this node (watch parties). Starts the connection to the configured relays, which is how others reach
   * a room made here.
   *
   * @return the room service
   */
  public synchronized com.example.jtorrent.room.RoomService rooms() {
    if (rooms == null) {
      startHomeRelay();
      com.example.jtorrent.room.RelayRoomTransport transport = roomTransport();
      rooms = new com.example.jtorrent.room.RoomService(roomIdentity, transport, this::linkRelays,
          com.example.jtorrent.room.RoomOptions.defaults(), this::connectGuestRelay);
      rooms.onHostingEnded(id -> movies().stop(id)); // the link of a shared movie does not outlive the hosting
    }
    return rooms;
  }

  /**
   * The movies this node shares with rooms (to be sent from the browser through the call server). FFmpeg is looked for
   * each time a movie is prepared, so installing it takes effect without a restart.
   *
   * @return the movie service
   */
  public synchronized com.example.jtorrent.watchparty.MovieService movies() {
    if (movies == null) {
      movies = new com.example.jtorrent.watchparty.MovieService(() -> {
        java.util.List<java.nio.file.Path> roots = new java.util.ArrayList<>();
        roots.add(java.nio.file.Path.of(config.getDownloadDirectory()));
        for (String root : config.getSharedRoots()) {
          roots.add(java.nio.file.Path.of(root));
        }
        return roots;
      }, () -> com.example.jtorrent.watchparty.FfmpegLocator.find(System.getenv(), programDirectory()));
    }
    return movies;
  }

  /**
   * The videos the host of a room can send, for choosing one.
   *
   * @return {@code videos}: each with path, name, folder, size and whether its download is finished
   */
  public java.util.Map<String, Object> shareableVideos() {
    java.util.Set<Path> unfinished = new java.util.HashSet<>();
    for (TorrentSession session : sessions.getAllSessions()) {
      unfinished.addAll(session.unfinishedFiles());
    }
    java.util.List<Object> videos = new java.util.ArrayList<>();
    for (com.example.jtorrent.watchparty.MovieService.Video video : movies().videos()) {
      java.util.Map<String, Object> entry = new java.util.LinkedHashMap<>();
      entry.put("path", video.file().toString());
      entry.put("name", video.file().getFileName().toString());
      entry.put("folder", video.folder());
      entry.put("size", video.size());
      entry.put("finished", !unfinished.contains(video.file()));
      videos.add(entry);
    }
    return java.util.Map.of("videos", videos);
  }

  private static java.nio.file.Path programDirectory() {
    try {
      java.nio.file.Path program = java.nio.file.Path.of(AppServices.class.getProtectionDomain().getCodeSource()
          .getLocation().toURI());
      return java.nio.file.Files.isDirectory(program) ? program : program.getParent();
    } catch (java.net.URISyntaxException | RuntimeException e) {
      return null; // not running from a known place: only the variable and the PATH are tried
    }
  }

  /**
   * The watch parties of this node: what the rooms watch together.
   *
   * @return the watch party service
   */
  public synchronized com.example.jtorrent.watchparty.WatchPartyService watchParties() {
    if (watchParties == null) {
      watchClock = new com.example.jtorrent.watchparty.SystemScheduler();
      watchParties = new com.example.jtorrent.watchparty.WatchPartyService(rooms(), this::player, this::addForPlayback,
          sessions::getSession, watchClock, new com.example.jtorrent.watchparty.WatchParty.Options());
    }
    return watchParties;
  }

  /**
   * Add a download for what a link, a magnet or a hash names, and start it, so that it can be played while it downloads.
   *
   * @param input a peernexus:// or https:// link, a magnet, or the hash of a download this node has
   * @return the download's hash
   * @throws Exception if it cannot be added
   */
  public String addForPlayback(String input) throws Exception {
    String hash;
    if (input.matches("[0-9a-fA-F]{40}")) {
      hash = input.toLowerCase(java.util.Locale.ROOT);
      if (sessions.getSession(hash) == null) {
        throw new IllegalArgumentException("This node has no download " + hash);
      }
    } else {
      try {
        hash = new com.example.jtorrent.share.ShareReceiver(sessions).add(input, Path.of(config.getDownloadDirectory()),
            false);
      } catch (IllegalStateException e) {
        // the host attaches a share of its own: this node has the download already, so it plays that one
        String message = e.getMessage() == null ? "" : e.getMessage();
        String known = "Torrent already exists: ";
        if (!message.startsWith(known) || sessions.getSession(message.substring(known.length()).trim()) == null) {
          throw e;
        }
        hash = message.substring(known.length()).trim();
      }
    }
    if (!sessions.getSession(hash).isRunning()) {
      sessions.startTorrent(hash);
    }
    return hash;
  }

  /** A node without relays of its own joins through the relay that its invitation names. */
  private void connectGuestRelay(java.util.List<java.net.URI> relays) throws IOException {
    IOException failure = null;
    for (java.net.URI relay : relays) {
      try {
        com.example.jtorrent.relay.RelayClient old = guestRelay;
        if (old != null) {
          old.close();
        }
        guestRelay = com.example.jtorrent.relay.RelayClient.connect(
            com.example.jtorrent.relay.RelayEndpoint.parse(relay.toString()), roomIdentity,
            roomTransport().incoming(), null);
        return;
      } catch (IOException | IllegalArgumentException e) {
        failure = e instanceof IOException io ? io : new IOException(e.getMessage(), e);
      }
    }
    throw failure == null ? new IOException("The invitation names no relay") : failure;
  }

  /**
   * Use this service to open direct connections instead of the one made from the settings (tests run it over an
   * emulated network). Call before sharing starts.
   *
   * @param service the service
   */
  public synchronized void usePunchService(com.example.jtorrent.holepunch.PunchService service) {
    this.punchService = service;
  }

  /**
   * Use another list of this computer's addresses as the ones a direct connection can reach it at (tests pass the
   * loopback address). Call before sharing starts.
   *
   * @param addresses lists the addresses
   */
  public synchronized void usePunchAddresses(java.util.function.Supplier<java.util.List<java.net.InetAddress>> addresses) {
    this.punchAddresses = addresses;
  }

  /**
   * Use another source of this computer's addresses and another clock for the check that notices network changes
   * (the application uses the system's; tests pass their own). Call before sharing starts.
   *
   * @param addresses lists the current addresses
   * @param runner runs the check periodically
   */
  public synchronized void watchNetwork(java.util.function.Supplier<java.util.Set<String>> addresses,
      PeriodicRunner runner) {
    this.networkAddresses = addresses;
    this.networkRunner = runner;
  }

  /**
   * Use this DHT node to publish the sender record instead of starting one (tests pass a node of their own network).
   * Call before sharing starts.
   *
   * @param dht gives the node to publish through
   */
  public synchronized void useRecordDht(java.util.function.Supplier<com.example.jtorrent.dht.DhtNode> dht) {
    this.recordDhtSource = dht;
  }

  private volatile com.example.jtorrent.net.NetworkReport networkReport;
  private volatile long networkReportAt;

  /**
   * Check how this computer is connected: addresses, NAT, port mapping, carrier-grade NAT, the relay. A result is kept
   * for a minute, because the check waits for the router and the relay.
   *
   * @param refresh true to check again whatever the age of the last result
   * @return the report
   */
  public com.example.jtorrent.net.NetworkReport networkReport(boolean refresh) {
    synchronized (networkLock) {
      return checkNetwork(refresh);
    }
  }

  private final Object networkLock = new Object();

  private com.example.jtorrent.net.NetworkReport checkNetwork(boolean refresh) {
    if (!refresh && networkReport != null && System.nanoTime() - networkReportAt < 60_000_000_000L) {
      return networkReport;
    }
    java.util.List<com.example.jtorrent.relay.RelayEndpoint> relays = new java.util.ArrayList<>();
    for (String relay : config.getRelays()) {
      try {
        relays.add(com.example.jtorrent.relay.RelayEndpoint.parse(relay));
      } catch (IllegalArgumentException e) {
        // a relay that cannot be read is reported when it is connected to
      }
    }
    sessions.startListening();
    networkReport = com.example.jtorrent.net.NetworkDoctor.run(relays, new SystemProbes());
    networkReportAt = System.nanoTime();
    return networkReport;
  }

  /** The probes on the real network: the shared UDP port, the relays, the router. */
  private final class SystemProbes implements com.example.jtorrent.net.NetworkDoctor.Probes {
    @Override
    public java.util.List<java.net.InetAddress> localAddresses() {
      return punchAddresses.get();
    }

    @Override
    public int localPort() {
      com.example.jtorrent.utp.UdpPort udp = sessions.udpPort();
      return udp == null ? 0 : udp.localPort();
    }

    @Override
    public java.util.List<com.example.jtorrent.net.NetworkClassifier.Observation> observe(
        java.util.List<com.example.jtorrent.relay.RelayEndpoint> relays) {
      com.example.jtorrent.utp.UdpPort udp = sessions.udpPort();
      java.util.List<com.example.jtorrent.net.NetworkClassifier.Observation> seen = new java.util.ArrayList<>();
      if (udp == null) {
        return seen;
      }
      for (com.example.jtorrent.relay.RelayEndpoint relay : relays) {
        java.net.InetSocketAddress target = new java.net.InetSocketAddress(relay.host(), relay.udpPort());
        com.example.jtorrent.holepunch.Reflexive.discover(udp, target, java.time.Duration.ofSeconds(3))
            .ifPresent(mapped -> seen.add(new com.example.jtorrent.net.NetworkClassifier.Observation(
                relay.host() + ":" + relay.udpPort(), mapped)));
      }
      return seen;
    }

    @Override
    public java.util.Optional<String> portMappingMethod() {
      awaitMapping();
      return sessions.portMappingMethod();
    }

    @Override
    public java.util.Optional<java.net.InetAddress> routerExternal() {
      return sessions.portMappingExternalAddress();
    }

    /** The router is asked in the background when the port opens; wait a few seconds for its answer. */
    private void awaitMapping() {
      if (!config.isUpnpEnabled()) {
        return;
      }
      long deadline = System.nanoTime() + 6_000_000_000L;
      while (sessions.portMappingMethod().isEmpty() && System.nanoTime() < deadline) {
        try {
          Thread.sleep(200);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }

    @Override
    public long latencyMillis(com.example.jtorrent.relay.RelayEndpoint relay) {
      long started = System.nanoTime();
      try (java.net.Socket socket = new java.net.Socket()) {
        socket.connect(new java.net.InetSocketAddress(relay.host(), relay.port()), 3_000);
        return (System.nanoTime() - started) / 1_000_000;
      } catch (IOException e) {
        return -1;
      }
    }
  }

  /**
   * The relays a link made here names: the web addresses of the configured relays (a raw TCP relay cannot be named in a
   * link; recipients find it in the DHT record instead).
   *
   * @return http(s) addresses, in configuration order
   */
  public java.util.List<java.net.URI> linkRelays() {
    java.util.List<java.net.URI> relays = new java.util.ArrayList<>();
    for (String relay : config.getRelays()) {
      try {
        com.example.jtorrent.relay.RelayEndpoint.parse(relay).linkAddress().ifPresent(relays::add);
      } catch (IllegalArgumentException e) {
        // reported when the relay is connected to; a link just leaves it out
      }
    }
    return relays;
  }

  /**
   * The direct addresses a link made here carries: this computer's addresses and the ones the relay sees it at, those
   * a link can hold, IPv6 first.
   *
   * @return {@code host:port} and {@code [v6]:port} texts
   */
  public java.util.List<String> linkAddresses() {
    java.util.List<com.example.jtorrent.relay.RelayEndpoint> endpoints = new java.util.ArrayList<>();
    for (String relay : config.getRelays()) {
      try {
        endpoints.add(com.example.jtorrent.relay.RelayEndpoint.parse(relay));
      } catch (IllegalArgumentException e) {
        // skipped, as above
      }
    }
    sessions.startListening();
    java.util.List<String> addresses = new java.util.ArrayList<>();
    for (com.example.jtorrent.holepunch.Candidate candidate : punchService(endpoints).localCandidates()) {
      java.net.InetSocketAddress address = candidate.address();
      String host = address.getAddress().getHostAddress();
      if (host.contains("%")) {
        host = host.substring(0, host.indexOf('%'));
      }
      String text = (address.getAddress() instanceof java.net.Inet6Address ? "[" + host + "]" : host) + ":"
          + address.getPort();
      try {
        com.example.jtorrent.share.ShareLink.of(new byte[20], null, java.util.List.of(), java.util.List.of(text), null,
            -1, null);
        addresses.add(text);
      } catch (com.example.jtorrent.share.ShareLinkException e) {
        // an address a link cannot hold (loopback is allowed, "any" is not)
      }
    }
    return addresses;
  }

  /**
   * Finds senders for links: through the relays of the link and, when those are stale, through the sender's record in
   * the DHT.
   *
   * @return a locator
   */
  public synchronized com.example.jtorrent.share.SenderLocator senderLocator() {
    recordDhtRequested = true;
    refreshRecordDht();
    return new com.example.jtorrent.share.SenderLocator(java.time.Duration.ofSeconds(15),
        () -> activeRecordDht);
  }

  /** Update lookup and publication together without reconnecting a healthy home relay. */
  private synchronized void refreshRecordDht() {
    if (!recordDhtRequested) {
      return;
    }
    if (!config.isDhtEnabled()) {
      stopRecordDht();
      return;
    }
    if (activeRecordDht != null && recordDhtSource == null
        && !activeRecordDht.usesBootstrapNodes(config.getDhtBootstrapNodes())) {
      stopRecordDht();
    }
    if (activeRecordDht == null) {
      activeRecordDht = recordDhtSource == null ? com.example.jtorrent.share.RecordLookup.open(config)
          : recordDhtSource.get();
    }
    var node = activeRecordDht;
    if (node != null && recordPublisher == null && publisherFactory != null) {
      var publisher = publisherFactory.apply(node);
      recordPublisher = publisher;
      publisher.start();
      if (homeRelay != null) {
        // Re-enabling DHT does not produce another relay-connected callback.
        recordRejoin = Thread.ofVirtual().name("record-rejoin").start(() -> {
          if (node.awaitFirstContact(15_000) && activeRecordDht == node) {
            publisher.publishNow();
          }
        });
      }
    }
  }

  private void stopRecordDht() {
    var old = activeRecordDht;
    activeRecordDht = null;
    if (recordRejoin != null) {
      recordRejoin.interrupt();
      recordRejoin = null;
    }
    if (old != null && recordDhtSource == null) {
      old.close();
    }
    if (recordPublisher != null) {
      recordPublisher.close();
      recordPublisher = null;
    }
  }

  /** What this node tells the DHT: its home relay first, then the other configured relays (up to four). */
  private com.example.jtorrent.share.SenderRecord senderRecord(
      java.util.List<com.example.jtorrent.relay.RelayEndpoint> endpoints) {
    java.util.List<String> relays = new java.util.ArrayList<>();
    // Publication holds the publisher lock. Do not take the service lock in reverse order.
    com.example.jtorrent.relay.HomeRelay home = homeRelay;
    if (home != null) {
      home.endpoint().ifPresent(endpoint -> relays.add(endpoint.url()));
    }
    for (com.example.jtorrent.relay.RelayEndpoint endpoint : endpoints) {
      if (relays.size() < com.example.jtorrent.share.SenderRecord.MAX_RELAYS && !relays.contains(endpoint.url())) {
        relays.add(endpoint.url());
      }
    }
    return new com.example.jtorrent.share.SenderRecord(relays, java.util.List.of());
  }

  private synchronized void publishRecord() {
    if (recordPublisher != null) {
      recordPublisher.changed();
    }
  }

  /**
   * What to tell the user when sharing over the internet is not possible because no relay is configured.
   *
   * @return the explanation, or empty when a relay is configured
   */
  public java.util.Optional<String> relayAdvice() {
    if (!config.getRelays().isEmpty()) {
      return java.util.Optional.empty();
    }
    return java.util.Optional.of("No relay is configured. Sharing over the internet needs a relay: without one a link "
        + "only works on the same network or where the other side can reach this computer directly. Add the address "
        + "of a relay you run (or were given) under \"relays\" in config.json; the README explains how to run one "
        + "under \"Running a relay\".");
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
   * @return control to disconnect a peer and to ban an address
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

  private com.example.jtorrent.player.PlayerService player;

  /**
   * The player: plays a file of a download while it is still downloading.
   *
   * @return the player service
   */
  public synchronized com.example.jtorrent.player.PlayerService player() {
    if (player == null) {
      player = com.example.jtorrent.player.PlayerService.standard(this::streaming, sessions::getSession);
      sessions.onRemoved(player::removed);
    }
    return player;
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
      sessions.onRemoved(created::stopStreaming);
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
    synchronized (store) {
      return importAndSaveBlocklist(file);
    }
  }

  private int importAndSaveBlocklist(java.io.File file) {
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
    refreshRecordDht();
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
    if (shares != null) {
      shares.close();
    }
    if (movies != null) {
      movies.close();
      movies = null;
    }
    if (watchParties != null) {
      watchParties.close();
      watchParties = null;
    }
    if (watchClock != null) {
      watchClock.close();
      watchClock = null;
    }
    if (rooms != null) {
      rooms.close();
      rooms = null;
    }
    if (guestRelay != null) {
      guestRelay.close();
      guestRelay = null;
    }
    if (roomTransport != null) {
      roomTransport.close();
      roomTransport = null;
    }
    if (networkWatcher != null) {
      networkWatcher.close();
      networkWatcher = null;
    }
    recordDhtRequested = false;
    publisherFactory = null;
    stopRecordDht();
    if (homeRelay != null) {
      homeRelay.close();
      homeRelay = null;
    }
    if (punchService != null) {
      punchService.close();
      punchService = null;
    }
    if (player != null) {
      player.close();
    }
    if (streaming != null) {
      streaming.stop();
    }
    if (shareExecutor != null) {
      shareExecutor.shutdownNow();
    }
    sessions.shutdown();
  }
}
