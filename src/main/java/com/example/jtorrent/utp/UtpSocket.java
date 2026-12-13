package com.example.jtorrent.utp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

/**
 * A uTP connection as a {@link Socket}, so the peer wire protocol, MSE and Noise run over it unchanged. Only the
 * stream, timeout and address methods are meaningful; socket options that only TCP has are accepted and ignored.
 */
public final class UtpSocket extends Socket {

  private final UtpMultiplexer mux;
  private volatile UtpConnection connection;
  private volatile int soTimeoutMillis;
  private volatile boolean closed;
  private final InputStream in = new Input();
  private final OutputStream out = new Output();

  UtpSocket(UtpMultiplexer mux, UtpConnection connection) {
    this.mux = mux;
    this.connection = connection;
  }

  @Override
  public void connect(SocketAddress endpoint) throws IOException {
    connect(endpoint, 0);
  }

  @Override
  public void connect(SocketAddress endpoint, int timeout) throws IOException {
    if (!(endpoint instanceof InetSocketAddress address) || address.isUnresolved()) {
      throw new IllegalArgumentException("A resolved address is needed");
    }
    if (connection != null) {
      throw new SocketException("Already connected");
    }
    UtpConnection c = mux.open(address);
    connection = c;
    long deadline = timeout > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout) : Long.MAX_VALUE;
    mux.lock.lock();
    try {
      while (c.state == UtpConnection.State.SYN_SENT) {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
          c.fail(new SocketTimeoutException("uTP connect to " + address + " timed out"));
          break;
        }
        c.changed.awaitNanos(left);
      }
      if (c.state != UtpConnection.State.CONNECTED) {
        throw c.failure;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      c.fail(new SocketException("Interrupted"));
      throw new SocketException("Interrupted while connecting");
    } finally {
      mux.lock.unlock();
    }
  }

  @Override
  public InputStream getInputStream() throws IOException {
    requireConnected();
    return in;
  }

  @Override
  public OutputStream getOutputStream() throws IOException {
    requireConnected();
    return out;
  }

  private void requireConnected() throws SocketException {
    if (closed) {
      throw new SocketException("Socket is closed");
    }
    if (connection == null) {
      throw new SocketException("Socket is not connected");
    }
  }

  @Override
  public void setSoTimeout(int timeout) throws SocketException {
    if (timeout < 0) {
      throw new IllegalArgumentException("timeout < 0");
    }
    soTimeoutMillis = timeout;
  }

  @Override
  public int getSoTimeout() {
    return soTimeoutMillis;
  }

  @Override
  public boolean isConnected() {
    UtpConnection c = connection;
    return c != null && c.state != UtpConnection.State.SYN_SENT;
  }

  @Override
  public boolean isClosed() {
    return closed;
  }

  @Override
  public boolean isBound() {
    return connection != null;
  }

  @Override
  public InetAddress getInetAddress() {
    UtpConnection c = connection;
    return c == null ? null : c.remote.getAddress();
  }

  @Override
  public int getPort() {
    UtpConnection c = connection;
    return c == null ? 0 : c.remote.getPort();
  }

  @Override
  public SocketAddress getRemoteSocketAddress() {
    UtpConnection c = connection;
    return c == null ? null : c.remote;
  }

  @Override
  public InetAddress getLocalAddress() {
    return InetAddress.getLoopbackAddress();
  }

  @Override
  public int getLocalPort() {
    return -1;
  }

  @Override
  public SocketAddress getLocalSocketAddress() {
    return null;
  }

  @Override
  public void setTcpNoDelay(boolean on) {
    // uTP sends on flush; there is nothing to switch
  }

  @Override
  public void setKeepAlive(boolean on) {
    // uTP always sends keep-alives
  }

  @Override
  public void setSoLinger(boolean on, int linger) {
    // close() always sends what is queued, then a FIN
  }

  @Override
  public void setReceiveBufferSize(int size) {
    // the receive window is fixed
  }

  @Override
  public void setSendBufferSize(int size) {
    // the send buffer is fixed
  }

  @Override
  public void shutdownOutput() throws IOException {
    UtpConnection c = connection;
    if (c == null) {
      return;
    }
    mux.lock.lock();
    try {
      c.finPending = true;
      c.pump(mux.now());
    } finally {
      mux.lock.unlock();
    }
  }

  /**
   * Closes after sending what is queued: the FIN follows the last byte, and the connection is forgotten once the
   * other side has acknowledged it.
   */
  @Override
  public void close() {
    if (closed) {
      return;
    }
    closed = true;
    UtpConnection c = connection;
    if (c == null) {
      return;
    }
    mux.lock.lock();
    try {
      c.closedByUser = true;
      c.readable.clear();
      c.readableBytes = 0;
      if (c.state == UtpConnection.State.SYN_SENT) {
        c.fail(new SocketException("Socket closed"));
      } else {
        c.finPending = true;
        c.pump(mux.now());
      }
      c.changed.signalAll();
    } finally {
      mux.lock.unlock();
    }
  }

  /**
   * The congestion window (LEDBAT), in bytes.
   *
   * @return the window, 0 before connecting
   */
  public long congestionWindow() {
    UtpConnection c = connection;
    if (c == null) {
      return 0;
    }
    mux.lock.lock();
    try {
      return c.maxWindow;
    } finally {
      mux.lock.unlock();
    }
  }

  /**
   * The smoothed round-trip time.
   *
   * @return microseconds, 0 before the first sample
   */
  public long roundTripMicros() {
    UtpConnection c = connection;
    if (c == null) {
      return 0;
    }
    mux.lock.lock();
    try {
      return c.rttMicros;
    } finally {
      mux.lock.unlock();
    }
  }

  @Override
  public String toString() {
    UtpConnection c = connection;
    return "UtpSocket[" + (c == null ? "unconnected" : c.remote) + "]";
  }

  private final class Input extends InputStream {

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      java.util.Objects.checkFromIndexSize(off, len, b.length);
      if (len == 0) {
        return 0;
      }
      UtpConnection c = connection;
      int timeout = soTimeoutMillis;
      long deadline = timeout > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout) : Long.MAX_VALUE;
      mux.lock.lock();
      try {
        while (true) {
          if (closed) {
            throw new SocketException("Socket closed");
          }
          if (c.readableBytes > 0) {
            int n = 0;
            while (n < len && !c.readable.isEmpty()) {
              byte[] head = c.readable.peek();
              int take = Math.min(len - n, head.length - c.readableOffset);
              System.arraycopy(head, c.readableOffset, b, off + n, take);
              n += take;
              c.readableOffset += take;
              if (c.readableOffset == head.length) {
                c.readable.poll();
                c.readableOffset = 0;
              }
            }
            c.readableBytes -= n;
            c.afterRead(mux.now());
            return n;
          }
          if (c.eof) {
            return -1;
          }
          if (c.state == UtpConnection.State.FAILED) {
            throw c.failure;
          }
          long left = deadline - System.nanoTime();
          if (left <= 0) {
            throw new SocketTimeoutException("Read timed out");
          }
          c.changed.awaitNanos(left);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new java.io.InterruptedIOException("Interrupted while reading");
      } finally {
        mux.lock.unlock();
      }
    }

    @Override
    public int available() {
      UtpConnection c = connection;
      mux.lock.lock();
      try {
        return (int) Math.min(Integer.MAX_VALUE, c.readableBytes);
      } finally {
        mux.lock.unlock();
      }
    }

    @Override
    public void close() {
      UtpSocket.this.close();
    }
  }

  private final class Output extends OutputStream {

    @Override
    public void write(int b) throws IOException {
      write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      java.util.Objects.checkFromIndexSize(off, len, b.length);
      UtpConnection c = connection;
      mux.lock.lock();
      try {
        int at = off;
        int end = off + len;
        while (at < end) {
          checkWritable(c);
          long room = UtpConnection.SEND_BUFFER - c.sendQueued - c.bytesInFlight;
          if (room <= 0) {
            c.flushRequested = true;
            c.pump(mux.now());
            c.changed.await(1, TimeUnit.SECONDS);
            continue;
          }
          int n = (int) Math.min(room, end - at);
          c.enqueue(java.util.Arrays.copyOfRange(b, at, at + n));
          at += n;
          c.pump(mux.now());
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new java.io.InterruptedIOException("Interrupted while writing");
      } finally {
        mux.lock.unlock();
      }
    }

    @Override
    public void flush() throws IOException {
      UtpConnection c = connection;
      mux.lock.lock();
      try {
        checkWritable(c);
        c.flushRequested = true;
        c.pump(mux.now());
      } finally {
        mux.lock.unlock();
      }
    }

    private void checkWritable(UtpConnection c) throws IOException {
      if (closed || c.finPending) {
        throw new SocketException("Socket closed");
      }
      if (c.state == UtpConnection.State.FAILED) {
        throw c.failure;
      }
    }

    @Override
    public void close() {
      UtpSocket.this.close();
    }
  }
}
