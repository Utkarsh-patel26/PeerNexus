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

  /**
   * This session as an input stream, for protocols that run over a byte stream (Noise, the BitTorrent wire protocol).
   *
   * @param readTimeout how long one read waits for data before failing with a timeout
   * @return the stream; it ends when the session ends
   */
  public java.io.InputStream inputStream(Duration readTimeout) {
    return inputStream(() -> readTimeout);
  }

  /**
   * This session as an input stream whose read timeout can change while it is in use (a socket's timeout is set after
   * the stream is made).
   *
   * @param readTimeout gives how long one read waits for data before failing with a timeout
   * @return the stream; it ends when the session ends
   */
  public java.io.InputStream inputStream(java.util.function.Supplier<Duration> readTimeout) {
    return new java.io.InputStream() {
      private byte[] chunk = new byte[0];
      private int at;
      private boolean ended;

      private boolean fill() throws java.io.IOException {
        while (at >= chunk.length) {
          if (ended) {
            return false;
          }
          byte[] next;
          try {
            next = receive(readTimeout.get());
          } catch (RelayException e) {
            ended = true;
            return false;
          }
          if (next == null) {
            throw new java.net.SocketTimeoutException("Nothing arrived through the relay for "
                + readTimeout.get().toSeconds() + " s");
          }
          chunk = next;
          at = 0;
        }
        return true;
      }

      @Override
      public int read() throws java.io.IOException {
        return fill() ? chunk[at++] & 0xff : -1;
      }

      @Override
      public int read(byte[] b, int off, int len) throws java.io.IOException {
        if (len == 0) {
          return 0;
        }
        if (!fill()) {
          return -1;
        }
        int n = Math.min(len, chunk.length - at);
        System.arraycopy(chunk, at, b, off, n);
        at += n;
        return n;
      }

      @Override
      public int available() {
        return chunk.length - at;
      }

      @Override
      public void close() {
        RelaySession.this.close();
      }
    };
  }

  /**
   * This session as an output stream; data goes out on flush or once 16 KiB are buffered.
   *
   * @return the stream
   */
  public java.io.OutputStream outputStream() {
    return new java.io.OutputStream() {
      private final java.io.ByteArrayOutputStream pending = new java.io.ByteArrayOutputStream();

      @Override
      public synchronized void write(int b) throws java.io.IOException {
        pending.write(b);
        if (pending.size() >= CHUNK) {
          flush();
        }
      }

      @Override
      public synchronized void write(byte[] b, int off, int len) throws java.io.IOException {
        pending.write(b, off, len);
        if (pending.size() >= CHUNK) {
          flush();
        }
      }

      @Override
      public synchronized void flush() throws java.io.IOException {
        if (pending.size() > 0) {
          byte[] data = pending.toByteArray();
          pending.reset();
          send(data);
        }
      }

      @Override
      public void close() throws java.io.IOException {
        flush();
        RelaySession.this.close();
      }
    };
  }

  /** End the session; the other node is told, and a read that waits here ends at once. */
  public void close() {
    if (!closed) {
      closed = true;
      client.closeSession(id);
      inbound.offer(END);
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
