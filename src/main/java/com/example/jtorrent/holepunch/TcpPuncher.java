package com.example.jtorrent.holepunch;

import com.example.jtorrent.net.TcpDialer;
import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * TCP simultaneous open: both nodes connect to each other from their listening port at the same moment. Each SYN
 * makes the sender's NAT accept the other's, and the two SYNs crossing in the network make one connection (RFC 9293,
 * "simultaneous open"). A connection attempt that is refused because the other SYN has not left yet is simply tried
 * again until the time is up.
 */
public final class TcpPuncher {

  /** Time one attempt may take before the next candidate is tried. */
  static final int ATTEMPT_MILLIS = 1_000;
  /** Pause between rounds. */
  static final long PAUSE_MILLIS = 50;

  private TcpPuncher() {
  }

  /**
   * Connect to the other node from the given local port.
   *
   * @param localPort the port this node listens on (reuse is switched on, so the listener may keep it)
   * @param remote the other node's addresses, in the order to try them
   * @param timeout how long to keep trying
   * @return the connected socket, or empty if no attempt worked
   * @throws InterruptedException if the thread is interrupted
   */
  public static Optional<Socket> simultaneousOpen(int localPort, List<Candidate> remote, Duration timeout)
      throws InterruptedException {
    return simultaneousOpen(TcpDialer.system(), localPort, remote, timeout);
  }

  /**
   * Connect to the other node from the given local port through a dialer.
   *
   * @param dialer opens each attempt
   * @param localPort the port this node listens on
   * @param remote the other node's addresses, in the order to try them
   * @param timeout how long to keep trying
   * @return the connected socket, or empty if no attempt worked
   * @throws InterruptedException if the thread is interrupted
   */
  public static Optional<Socket> simultaneousOpen(TcpDialer dialer, int localPort, List<Candidate> remote,
      Duration timeout) throws InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      for (Candidate c : remote.subList(0, Math.min(Candidate.MAX, remote.size()))) {
        try {
          long left = Math.max(1, (deadline - System.nanoTime()) / 1_000_000);
          return Optional.of(dialer.dial(localPort, c.address(), (int) Math.min(ATTEMPT_MILLIS, left)));
        } catch (IOException e) {
          // refused, filtered or timed out: the next candidate, and the next round
        }
      }
      Thread.sleep(PAUSE_MILLIS);
    }
    return Optional.empty();
  }
}
