package com.example.jtorrent.holepunch;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * Makes two nodes start punching at the same moment (the DCUtR way). Over a relay session the initiator sends its
 * addresses and a nonce, the other node answers with its addresses, and the initiator measures that round trip. It
 * then sends SYNC: the other node starts punching when SYNC arrives, the initiator half a round trip after sending
 * it, so both begin sending at the same moment however slow the relay path is.
 */
public final class PunchCoordinator {

  /** The relay session the two nodes talk over: whole messages, in order. */
  public interface Channel {
    /**
     * Send one message.
     *
     * @param data the bytes
     * @throws IOException if the session is gone
     */
    void send(byte[] data) throws IOException;

    /**
     * Wait for the next message.
     *
     * @param timeout how long to wait
     * @return the message, or null if none came in time
     * @throws IOException if the session is gone
     */
    byte[] receive(Duration timeout) throws IOException;
  }

  /** Runs a task after a delay. */
  @FunctionalInterface
  public interface Delayer {
    /**
     * Run the task after the delay.
     *
     * @param millis the delay
     * @param task what to run
     */
    void after(long millis, Runnable task);
  }

  /**
   * Both nodes' addresses and the shared nonce, handed over at the moment to start punching.
   *
   * @param remote the other node's addresses, in the order to try them
   * @param nonce the initiator's nonce
   * @param initiator true on the node that opened the exchange (it dials once a hole is open)
   * @param roundTripMillis the measured round trip (0 on the responder)
   */
  public record Go(List<Candidate> remote, byte[] nonce, boolean initiator, long roundTripMillis) {
  }

  private final Channel channel;
  private final LongSupplier nanos;
  private final Delayer delayer;
  private final Supplier<List<Candidate>> local;
  private final RandomGenerator random;

  /**
   * Create a coordinator.
   *
   * @param channel the relay session to the other node
   * @param nanos a monotonic clock in nanoseconds
   * @param delayer runs the initiator's delayed start
   * @param local this node's addresses
   * @param random picks the nonce
   */
  public PunchCoordinator(Channel channel, LongSupplier nanos, Delayer delayer, Supplier<List<Candidate>> local,
      RandomGenerator random) {
    this.channel = channel;
    this.nanos = nanos;
    this.delayer = delayer;
    this.local = local;
    this.random = random;
  }

  /**
   * Run the exchange as the node that wants the direct connection. Returns once SYNC is sent; the go callback runs
   * half a round trip later.
   *
   * @param timeout how long to wait for the other node's answer
   * @param go called at the moment to start punching
   * @throws IOException if the other node does not answer in time, answers badly or the session is gone
   */
  public void initiate(Duration timeout, Consumer<Go> go) throws IOException {
    byte[] nonce = new byte[PunchMessage.NONCE_LENGTH];
    for (int i = 0; i < nonce.length; i++) {
      nonce[i] = (byte) random.nextInt(256);
    }
    // Gathering local addresses can take seconds. None of that time is relay latency.
    byte[] hello = new PunchMessage(PunchMessage.HELLO, nonce, local.get()).encode();
    long sentAt = nanos.getAsLong();
    channel.send(hello);
    PunchMessage answer = PunchMessage.decode(channel.receive(timeout)).orElseThrow(
        () -> new IOException("The other node did not answer the punch request"));
    long roundTripMillis = (nanos.getAsLong() - sentAt) / 1_000_000;
    if (answer.type() != PunchMessage.HELLO || !Arrays.equals(answer.nonce(), nonce)) {
      throw new IOException("The other node's punch answer does not match the request");
    }
    List<Candidate> remote = Candidate.inOrderToTry(answer.candidates());
    channel.send(new PunchMessage(PunchMessage.SYNC, nonce, List.of()).encode());
    delayer.after(roundTripMillis / 2, () -> go.accept(new Go(remote, nonce, true, roundTripMillis)));
  }

  /**
   * Run the exchange as the node that was asked. Returns after the go callback ran, at the moment SYNC arrived.
   *
   * @param timeout how long to wait for each message of the initiator
   * @param go called at the moment to start punching
   * @throws IOException if the initiator does not continue in time or sends something else
   */
  public void respond(Duration timeout, Consumer<Go> go) throws IOException {
    // The coordination session is already open. Gather in parallel with the initiator, before its HELLO.
    List<Candidate> candidates = local.get();
    Optional<PunchMessage> hello = PunchMessage.decode(channel.receive(timeout));
    if (hello.isEmpty() || hello.get().type() != PunchMessage.HELLO) {
      throw new IOException("Expected a punch request");
    }
    byte[] nonce = hello.get().nonce();
    List<Candidate> remote = Candidate.inOrderToTry(hello.get().candidates());
    channel.send(new PunchMessage(PunchMessage.HELLO, nonce, candidates).encode());
    Optional<PunchMessage> sync = PunchMessage.decode(channel.receive(timeout));
    if (sync.isEmpty() || sync.get().type() != PunchMessage.SYNC || !Arrays.equals(sync.get().nonce(), nonce)) {
      throw new IOException("Expected the signal to start punching");
    }
    go.accept(new Go(remote, nonce, false, 0));
  }
}
