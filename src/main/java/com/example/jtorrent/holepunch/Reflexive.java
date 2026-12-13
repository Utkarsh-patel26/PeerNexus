package com.example.jtorrent.holepunch;

import com.example.jtorrent.utp.UdpPort;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Asks a relay's UDP port which address and port a datagram from the shared UDP port arrives from: the address
 * other nodes must use to reach this node's uTP port from outside its NAT. The question has to leave the port the
 * transfer uses, because a NAT gives each local port its own external one.
 */
public final class Reflexive {

  private static final byte[] REQUEST = "PNXD".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] REPLY = "PNXR".getBytes(StandardCharsets.US_ASCII);

  private Reflexive() {
  }

  /**
   * Ask the relay.
   *
   * @param port the shared UDP port
   * @param relayUdp the relay's UDP address
   * @param timeout how long to wait for the answer
   * @return the address the relay saw, or empty if it did not answer in time or answered badly
   */
  public static Optional<InetSocketAddress> discover(UdpPort port, InetSocketAddress relayUdp, Duration timeout) {
    byte[] nonce = new byte[8];
    new java.security.SecureRandom().nextBytes(nonce);
    CompletableFuture<InetSocketAddress> answer = new CompletableFuture<>();
    port.onMagic(REPLY, (data, from) -> parse(data, nonce).ifPresent(answer::complete));
    try {
      byte[] request = new byte[32];
      System.arraycopy(REQUEST, 0, request, 0, 4);
      System.arraycopy(nonce, 0, request, 4, 8);
      port.send(request, relayUdp);
      return Optional.of(answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
    } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
      return Optional.empty();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } finally {
      port.removeMagic(REPLY);
    }
  }

  /** Read the relay's answer: magic, the echoed nonce, the address length (4 or 16), the address and the port. */
  static Optional<InetSocketAddress> parse(byte[] data, byte[] nonce) {
    try {
      ByteBuffer body = ByteBuffer.wrap(data);
      body.position(4);
      byte[] echoed = new byte[8];
      body.get(echoed);
      if (!Arrays.equals(echoed, nonce)) {
        return Optional.empty();
      }
      int length = body.get() & 0xff;
      if (length != 4 && length != 16) {
        return Optional.empty();
      }
      byte[] ip = new byte[length];
      body.get(ip);
      int port = body.getShort() & 0xffff;
      return port == 0 ? Optional.empty() : Optional.of(new InetSocketAddress(InetAddress.getByAddress(ip), port));
    } catch (java.nio.BufferUnderflowException | java.net.UnknownHostException e) {
      return Optional.empty();
    }
  }
}
