package com.example.jtorrent.holepunch;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The relaying side of BEP 55: a peer that is connected to both sides introduces them. When peer A asks for a
 * rendezvous with B, the relay tells both to connect to each other at once, or answers A with the reason it cannot.
 */
public final class HolepunchRendezvous {

  /** A connected peer the relaying node can send extension messages to. */
  public interface Peer {
    /**
     * Whether the peer announced {@code ut_holepunch} in its extension handshake.
     *
     * @return true if it can be sent holepunch messages
     */
    boolean supportsHolepunch();

    /**
     * Send a holepunch message.
     *
     * @param message the message
     * @throws IOException if the peer is gone
     */
    void send(HolepunchMessage message) throws IOException;
  }

  private final Function<InetSocketAddress, Peer> connected;
  private final Predicate<InetSocketAddress> known;

  /**
   * Create the relay logic.
   *
   * @param connected finds the connected peer at an address (as that peer is known by its listening address), or null
   * @param known whether an address is a peer this node knows of, connected or not
   */
  public HolepunchRendezvous(Function<InetSocketAddress, Peer> connected, Predicate<InetSocketAddress> known) {
    this.connected = connected;
    this.known = known;
  }

  /**
   * Handle a rendezvous request.
   *
   * @param from the peer that asked
   * @param fromAddress the address {@code from} is known by (the one the target is told to connect to)
   * @param request the request, naming the target
   * @throws IOException if answering fails
   */
  public void handle(Peer from, InetSocketAddress fromAddress, HolepunchMessage request) throws IOException {
    InetSocketAddress target = request.address();
    if (target.equals(fromAddress)) {
      from.send(error(target, HolepunchMessage.ERR_NO_SELF));
      return;
    }
    Peer other = connected.apply(target);
    if (other == null) {
      from.send(error(target, known.test(target) ? HolepunchMessage.ERR_NOT_CONNECTED
          : HolepunchMessage.ERR_NO_SUCH_PEER));
      return;
    }
    if (!other.supportsHolepunch()) {
      from.send(error(target, HolepunchMessage.ERR_NO_SUPPORT));
      return;
    }
    other.send(new HolepunchMessage(HolepunchMessage.CONNECT, fromAddress, 0));
    from.send(new HolepunchMessage(HolepunchMessage.CONNECT, target, 0));
  }

  private static HolepunchMessage error(InetSocketAddress target, int code) {
    return new HolepunchMessage(HolepunchMessage.ERROR, target, code);
  }
}
