package com.example.jtorrent.relay;

import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** One forwarded stream between two nodes. Bytes are opaque to the relay and to this class. */
public final class RelaySession {

  private static final int CHUNK = 16 * 1024;
  private static final byte[] END = new byte[0];

  private final RelayClient client;
  private final long id;
  private final LinkedBlockingQueue<byte[]> inbound = new LinkedBlockingQueue<>(64);
  private volatile boolean closed;
  private volatile RelayException reason;

  RelaySession(RelayClient client, long id) {
    this.client = client;
    this.id = id;
  }

  /**
   * Send bytes to the other node; blocks while the relay is not taking more (backpressure).
   *
   * @param data the bytes
   * @throws RelayException if the session has ended
   */
  public void send(byte[] data) throws RelayException {
    for (int from = 0; from < data.length; from += CHUNK) {
      if (closed) {
        throw closedException();
      }
      client.write(RelayFrame.forSession(RelayFrame.DATA, id,
          java.util.Arrays.copyOfRange(data, from, Math.min(data.length, from + CHUNK))));
    }
  }

  /**
   * The next chunk from the other node.
   *
   * @param timeout how long to wait
   * @return the bytes, or null if nothing arrived in time
   * @throws RelayException if the session ended and everything it delivered has been read
   */
  public byte[] receive(Duration timeout) throws RelayException {
    try {
      byte[] chunk = inbound.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
      if (chunk == END) {
        inbound.offer(END);
        throw closedException();
      }
      return chunk;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  /** End the session; the other node is told. */
  public void close() {
    if (!closed) {
      closed = true;
      client.closeSession(id);
    }
  }

  public boolean isClosed() {
    return closed;
  }

  long id() {
    return id;
  }

  /** Called by the client's reader thread; blocks when the owner is not reading, so the relay's queue fills instead. */
  void deliver(byte[] data) throws InterruptedException {
    inbound.put(data);
  }

  void endedBy(RelayException why) {
    if (reason == null) {
      reason = why;
    }
    closed = true;
    inbound.offer(END);
  }

  private RelayException closedException() {
    RelayException why = reason;
    return why != null ? why : new RelayException(RelayFrame.ERR_SESSION_CLOSED, "session closed");
  }
}
