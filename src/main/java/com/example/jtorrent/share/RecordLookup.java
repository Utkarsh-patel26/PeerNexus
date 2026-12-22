package com.example.jtorrent.share;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import java.io.UncheckedIOException;
import java.net.SocketException;

/** The DHT node that reads (and publishes) sender records: its own socket, bootstrapped in the background. */
public final class RecordLookup {

  private RecordLookup() {
  }

  /**
   * Open a DHT node for sender records.
   *
   * @param config the settings (whether the DHT is on and which nodes to bootstrap from)
   * @return the node, or null when the DHT is switched off; the caller closes it
   * @throws UncheckedIOException if its socket cannot be opened
   */
  public static DhtNode open(Config config) {
    if (!config.isDhtEnabled()) {
      return null;
    }
    DhtNode node;
    try {
      node = new DhtNode(DhtSettings.onPort(0).bootstrapNodes(config.getDhtBootstrapNodes()));
    } catch (SocketException e) {
      throw new UncheckedIOException("The DHT node for sender records could not open its socket", e);
    }
    Thread.ofVirtual().name("record-dht-bootstrap").start(node::bootstrapConfigured);
    return node;
  }
}
