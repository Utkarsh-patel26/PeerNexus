package com.example.jtorrent.net;

import java.net.Socket;
import java.util.function.Supplier;

/** A transport that reaches a relayed peer's made-up address through a relay; every other address is left to TCP and uTP. */
public final class RelayTransport implements Supplier<Socket> {

  private final RelaySocket.Opener opener;

  /**
   * Create a transport.
   *
   * @param opener opens a session to a relayed peer
   */
  public RelayTransport(RelaySocket.Opener opener) {
    this.opener = opener;
  }

  @Override
  public Socket get() {
    return new RelaySocket(opener);
  }
}
