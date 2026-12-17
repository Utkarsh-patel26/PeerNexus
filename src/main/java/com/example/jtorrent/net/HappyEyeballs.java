package com.example.jtorrent.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Connect to a name that has both IPv6 and IPv4 addresses the way RFC 8305 asks: try the IPv6 address first, and if it has
 * not answered within a short delay start the IPv4 one beside it (then the next of each family, alternating); the first
 * connection that completes wins and the others are closed. A computer whose IPv6 route is broken then connects as fast as
 * the IPv4 one does, instead of after the whole connect timeout, and one whose IPv4 is the broken one is no worse off.
 */
public final class HappyEyeballs {

  /** How long an attempt may be alone before the next one starts (RFC 8305 recommends 250 ms). */
  public static final int ATTEMPT_DELAY_MILLIS = 250;

  /** One connection attempt, made by the system's sockets or by a test. */
  @FunctionalInterface
  public interface Connector {
    Socket connect(InetSocketAddress address, int timeoutMillis) throws IOException;
  }

  private HappyEyeballs() {
  }

  /**
   * Connect to a host and port.
   *
   * @param host a name or an address
   * @param port the port
   * @param timeoutMillis the time for the whole attempt
   * @return the connected socket
   * @throws IOException if no address answered in time
   */
  public static Socket connect(String host, int port, int timeoutMillis) throws IOException {
    List<InetAddress> addresses = List.of(InetAddress.getAllByName(host));
    return connect(addresses, port, timeoutMillis, ATTEMPT_DELAY_MILLIS, (address, timeout) -> {
      Socket socket = new Socket();
      try {
        socket.connect(address, timeout);
        return socket;
      } catch (IOException e) {
        try {
          socket.close();
        } catch (IOException ignored) {
          // nothing to close
        }
        throw e;
      }
    });
  }

  /**
   * The addresses in the order they are tried: IPv6 first, then alternating with IPv4, each family in the order the
   * resolver gave.
   *
   * @param addresses what the name resolved to
   * @return the order
   */
  public static List<InetAddress> interleaved(List<InetAddress> addresses) {
    List<InetAddress> v6 = new ArrayList<>();
    List<InetAddress> v4 = new ArrayList<>();
    for (InetAddress address : addresses) {
      (address.getAddress().length == 16 ? v6 : v4).add(address);
    }
    List<InetAddress> order = new ArrayList<>();
    for (int i = 0; i < Math.max(v6.size(), v4.size()); i++) {
      if (i < v6.size()) {
        order.add(v6.get(i));
      }
      if (i < v4.size()) {
        order.add(v4.get(i));
      }
    }
    return order;
  }

  /**
   * Connect to the first of the addresses that answers.
   *
   * @param addresses what the name resolved to
   * @param port the port
   * @param timeoutMillis the time for the whole attempt
   * @param delayMillis how long an attempt is alone before the next starts
   * @param connector makes one attempt
   * @return the connected socket
   * @throws IOException if none answered
   */
  public static Socket connect(List<InetAddress> addresses, int port, int timeoutMillis, int delayMillis,
      Connector connector) throws IOException {
    List<InetAddress> order = interleaved(addresses);
    if (order.isEmpty()) {
      throw new IOException("The name has no address");
    }
    if (order.size() == 1) {
      return connector.connect(new InetSocketAddress(order.get(0), port), timeoutMillis);
    }
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    CompletableFuture<Socket> winner = new CompletableFuture<>();
    AtomicInteger failed = new AtomicInteger();
    try {
      for (InetAddress address : order) {
        int left = (int) TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (left <= 0) {
          break;
        }
        CompletableFuture<Void> finished = new CompletableFuture<>();
        Thread.ofVirtual().name("happy-eyeballs").start(() -> {
          try {
            Socket socket = connector.connect(new InetSocketAddress(address, port), left);
            if (!winner.complete(socket)) {
              socket.close(); // somebody else got there first, or the caller has gone
            }
          } catch (IOException e) {
            if (failed.incrementAndGet() == order.size()) {
              winner.completeExceptionally(e);
            }
          } finally {
            finished.complete(null);
          }
        });
        // the next attempt starts when this one is delayMillis old, or at once when it has failed
        try {
          CompletableFuture.anyOf(winner, finished).get(Math.min(delayMillis, left), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
          continue;
        } catch (java.util.concurrent.ExecutionException e) {
          throw asIo(e.getCause());
        }
        if (winner.isDone() && !winner.isCompletedExceptionally()) {
          return winner.get();
        }
      }
      long remaining = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
      return winner.get(remaining, TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      throw new java.net.SocketTimeoutException("No address of the name answered in " + timeoutMillis + " ms");
    } catch (java.util.concurrent.ExecutionException e) {
      throw asIo(e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while connecting", e);
    } finally {
      // an attempt that connects after this returns finds the future done and closes its socket
      winner.completeExceptionally(new IOException("the connect is over"));
    }
  }

  private static IOException asIo(Throwable cause) {
    return cause instanceof IOException io ? io : new IOException(cause);
  }
}
