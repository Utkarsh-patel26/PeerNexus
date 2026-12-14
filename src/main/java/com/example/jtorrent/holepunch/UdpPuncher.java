package com.example.jtorrent.holepunch;

import com.example.jtorrent.utp.UdpPort;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Opens a path through the NATs between two nodes over UDP. Both sides send small probes from the shared UDP port to
 * every address the other might be at; a probe leaving a NAT makes it accept the other side's reply, so after a few
 * rounds each side hears the other. The address a probe arrives from, which is not always one that was announced
 * (a symmetric NAT picks a new port per destination), is the address to dial.
 */
public final class UdpPuncher {

  /** The first four bytes of every probe; not uTP (version nibble 0) and not a DHT message. */
  public static final byte[] MAGIC = "PNXP".getBytes(StandardCharsets.US_ASCII);
  /** A probe: sent every round until something comes back. */
  static final int PROBE = 0;
  /** The answer to a probe, so the prober learns the path works both ways. */
  static final int ACK = 1;
  /** Time between rounds of probes. */
  public static final long INTERVAL_MILLIS = 100;
  /** Most probes sent in one round (candidates are cut off beyond this). */
  static final int MAX_PER_ROUND = Candidate.MAX;

  private final UdpPort port;

  /**
   * Create a puncher on a port.
   *
   * @param port the shared UDP port: probes must leave from the port uTP will use
   */
  public UdpPuncher(UdpPort port) {
    this.port = port;
  }

  /**
   * Punch towards the other node's addresses until it is heard or the time is up.
   *
   * @param remote the other node's addresses, in the order to try them
   * @param nonce the exchange's nonce: probes without it are ignored
   * @param timeout how long to keep trying
   * @return the address the other node was heard from, or empty if it never was
   * @throws IOException if probes cannot be sent at all
   * @throws InterruptedException if the thread is interrupted
   */
  public Optional<InetSocketAddress> punch(List<Candidate> remote, byte[] nonce, Duration timeout)
      throws IOException, InterruptedException {
    CompletableFuture<InetSocketAddress> heard = new CompletableFuture<>();
    port.onMagic(MAGIC, (data, from) -> {
      if (data.length != 5 + nonce.length || !Arrays.equals(Arrays.copyOfRange(data, 5, data.length), nonce)) {
        return;
      }
      if (data[4] == PROBE) {
        try {
          port.send(packet(ACK, nonce), from); // the answer goes through the hole our own probes opened
        } catch (IOException e) {
          // the prober sends again next round
        }
      }
      if (data[4] == PROBE || data[4] == ACK) {
        heard.complete(from);
      }
    });
    try {
      long deadline = System.nanoTime() + timeout.toNanos();
      byte[] probe = packet(PROBE, nonce);
      int sent = 0;
      IOException failure = null;
      while (System.nanoTime() < deadline) {
        for (Candidate c : remote.subList(0, Math.min(MAX_PER_ROUND, remote.size()))) {
          try {
            port.send(probe, c.address());
            sent++;
          } catch (IOException e) {
            failure = e; // e.g. no route for one family: the others may still work
          }
        }
        try {
          return Optional.of(heard.get(INTERVAL_MILLIS, TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
          // next round
        } catch (java.util.concurrent.ExecutionException e) {
          throw new IOException(e.getCause());
        }
      }
      if (sent == 0 && failure != null) {
        throw failure;
      }
      return Optional.empty();
    } finally {
      port.removeMagic(MAGIC);
    }
  }

  private static byte[] packet(int type, byte[] nonce) {
    return ByteBuffer.allocate(5 + nonce.length).put(MAGIC).put((byte) type).put(nonce).array();
  }
}
