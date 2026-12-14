package com.example.jtorrent.net;

import java.net.Socket;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Remembers which incoming connections were made by a hole punch, so the peer list can say "punched" on the side that
 * accepted them too (the side that dialled knows it from how it connected).
 */
public final class PunchedSockets {

  private static final Set<Socket> MARKED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

  private PunchedSockets() {
  }

  /**
   * Note that a connection came from a hole punch.
   *
   * @param socket the connection
   * @return the same connection
   */
  public static Socket mark(Socket socket) {
    MARKED.add(socket);
    return socket;
  }

  /**
   * Serve a connection that a hole punch opened: it is marked first, so the connection shows as punched.
   *
   * @param punched the connection the punch opened
   * @param serve what serves an incoming connection
   */
  public static void handOver(Socket punched, java.util.function.Consumer<Socket> serve) {
    serve.accept(mark(punched));
  }

  /**
   * Whether a connection came from a hole punch.
   *
   * @param socket the connection
   * @return true when it was marked
   */
  public static boolean isMarked(Socket socket) {
    return MARKED.contains(socket);
  }
}
