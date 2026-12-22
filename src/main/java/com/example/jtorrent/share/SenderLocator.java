package com.example.jtorrent.share;

import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.MutableItem;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelaySession;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Finds a sender and opens a connection to it through a relay: first the relays named in the link and, when none of
 * them works (the link is old, the sender moved), the relays in the sender's signed DHT record.
 */
public final class SenderLocator {

  /**
   * A connection to the sender.
   *
   * @param client the recipient's connection to the relay (close it when done)
   * @param session the open session to the sender
   * @param via the relay that worked
   * @param fromDht true when the link's relays were stale and the DHT record supplied this one
   */
  public record Found(RelayClient client, RelaySession session, RelayEndpoint via, boolean fromDht) {
  }

  private static final Logger logger = Logger.getLogger(SenderLocator.class);

  private final java.util.function.Supplier<DhtNode> currentDht;
  private final NodeIdentity me;
  private final Duration perRelayTimeout;

  /**
   * Create a locator.
   *
   * @param dht the DHT to look records up in, or null to use the link's relays only
   * @param me this node's keys, to register at the relay
   * @param perRelayTimeout how long to wait for one relay to connect and the sender to answer
   */
  public SenderLocator(DhtNode dht, NodeIdentity me, Duration perRelayTimeout) {
    this(me, perRelayTimeout, () -> dht);
  }

  /** Follow the application's current DHT even for a link opened before the settings changed. */
  public SenderLocator(NodeIdentity me, Duration perRelayTimeout, java.util.function.Supplier<DhtNode> currentDht) {
    this.currentDht = currentDht;
    this.me = me;
    this.perRelayTimeout = perRelayTimeout;
  }

  /**
   * Look up a sender's published record.
   *
   * @param senderNodeId the sender's NodeId
   * @return the record, empty when none is published or it cannot be read
   */
  public Optional<SenderRecord> lookup(byte[] senderNodeId) {
    DhtNode dht = currentDht.get();
    if (dht == null) {
      return Optional.empty();
    }
    Optional<MutableItem> item = dht.getMutable(senderNodeId, RecordPublisher.SALT);
    if (item.isEmpty() || currentDht.get() != dht) {
      return Optional.empty();
    }
    try {
      return Optional.of(SenderRecord.decode(item.get().value()));
    } catch (IllegalArgumentException e) {
      logger.warn("A sender record in the DHT could not be read: %s", e.getMessage());
      return Optional.empty();
    }
  }

  /**
   * Open a connection to a sender.
   *
   * @param senderNodeId the sender's NodeId
   * @param linkRelays the relays from the link, tried first
   * @param tag the 32 opaque bytes the sender sees with the request
   * @return the connection
   * @throws IOException if no relay can connect the two
   */
  public Found open(byte[] senderNodeId, List<RelayEndpoint> linkRelays, byte[] tag) throws IOException {
    Set<RelayEndpoint> tried = new LinkedHashSet<>();
    for (RelayEndpoint relay : linkRelays) {
      if (tried.add(relay)) {
        Optional<Found> found = through(relay, senderNodeId, tag, false);
        if (found.isPresent()) {
          return found.get();
        }
      }
    }
    for (String address : lookup(senderNodeId).map(SenderRecord::relays).orElse(List.of())) {
      RelayEndpoint relay = RelayEndpoint.parse(address);
      if (tried.add(relay)) {
        Optional<Found> found = through(relay, senderNodeId, tag, true);
        if (found.isPresent()) {
          return found.get();
        }
      }
    }
    throw new IOException("The sender could not be reached through any relay (" + tried.size()
        + " tried, from the link and from the DHT)");
  }

  private Optional<Found> through(RelayEndpoint relay, byte[] senderNodeId, byte[] tag, boolean fromDht) {
    RelayClient client = null;
    try {
      client = RelayClient.connect(relay, me, new RelayClient.Incoming() {
        @Override
        public boolean accept(byte[] fromNodeId, byte[] requestTag) {
          return false;
        }

        @Override
        public void opened(RelaySession session, byte[] fromNodeId, byte[] requestTag) {
          session.close();
        }
      }, null);
      RelaySession session = client.open(senderNodeId, tag, perRelayTimeout);
      return Optional.of(new Found(client, session, relay, fromDht));
    } catch (IOException e) {
      logger.info("Relay %s did not connect us to the sender: %s", relay.host(), e.getMessage());
      if (client != null) {
        client.close();
      }
      return Optional.empty();
    }
  }
}
