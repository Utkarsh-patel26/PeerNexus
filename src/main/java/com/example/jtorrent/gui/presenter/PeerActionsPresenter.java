package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.PeerControl;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * The peer table's Disconnect and Ban actions: turns the address text of a table row into a call on the session and
 * a status message, so none of it depends on JavaFX.
 */
public final class PeerActionsPresenter {

  /** Result of an action, with a message for the status bar. */
  public record Outcome(boolean ok, String message) {
  }

  private final PeerControl control;

  /**
   * Create a presenter for a session.
   *
   * @param control the session whose peers are shown
   */
  public PeerActionsPresenter(PeerControl control) {
    this.control = control;
  }

  /**
   * Disconnect the peer shown as {@code host:port} (or {@code [ipv6]:port}).
   *
   * @param addressText address as listed in the table
   * @return outcome with a status message
   */
  public Outcome disconnect(String addressText) {
    InetSocketAddress address = parse(addressText);
    if (address == null) {
      return notAnAddress(addressText);
    }
    if (control.disconnectPeer(address)) {
      return new Outcome(true, "Disconnected " + addressText);
    }
    return new Outcome(false, addressText + " is no longer connected");
  }

  /**
   * Ban the IP of the peer shown as {@code host:port}: every connection from that IP is closed and it is refused
   * from then on, for all torrents.
   *
   * @param addressText address as listed in the table
   * @return outcome with a status message
   */
  public Outcome ban(String addressText) {
    InetSocketAddress address = parse(addressText);
    if (address == null) {
      return notAnAddress(addressText);
    }
    String ip = address.getAddress().getHostAddress();
    int closed = control.banPeer(ip);
    return new Outcome(true, "Banned " + ip + " (" + closed + (closed == 1 ? " connection" : " connections")
        + " closed)");
  }

  private static Outcome notAnAddress(String text) {
    return new Outcome(false, "Not a peer address: " + text);
  }

  /** Parse {@code a.b.c.d:port} or {@code [v6]:port}; names are never resolved. */
  private static InetSocketAddress parse(String text) {
    if (text == null) {
      return null;
    }
    String trimmed = text.trim();
    int colon = trimmed.lastIndexOf(':');
    if (colon <= 0 || colon == trimmed.length() - 1) {
      return null;
    }
    String host = trimmed.substring(0, colon);
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }
    boolean literal = host.matches("\\d{1,3}(\\.\\d{1,3}){3}") || (host.contains(":") && host.matches("[0-9a-fA-F:.]+"));
    if (!literal) {
      return null;
    }
    try {
      int port = Integer.parseInt(trimmed.substring(colon + 1));
      InetAddress ip = InetAddress.getByName(host);
      return new InetSocketAddress(ip, port);
    } catch (java.net.UnknownHostException | IllegalArgumentException e) {
      return null;
    }
  }
}
