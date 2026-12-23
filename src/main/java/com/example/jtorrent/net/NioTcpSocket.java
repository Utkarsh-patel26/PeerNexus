package com.example.jtorrent.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.concurrent.TimeUnit;

/**
 * A TCP connection as a {@link Socket} that can also be read into a direct buffer. The streams of a plain
 * {@code java.net.Socket} read into a temporary direct buffer and copy from it into the caller's array; a block of
 * 16 KiB that goes to disk, and is hashed, needs no array at all, so {@link #readDirect(ByteBuffer)} reads straight into
 * the buffer that the file is written from.
 *
 * <p>The connection is made like any other (a blocking connect with a timeout) and then works in non-blocking mode, with
 * a selector for the waits: that is how the read timeout of a socket ({@link #setSoTimeout}) is kept, which a blocking
 * channel does not have. A read that can be served at once never touches the selector. Like {@code UtpSocket}, only the
 * stream, timeout and address methods are meant to be used.
 *
 * <p>One thread reads and any number write (writes are taken one at a time, like those of a socket).
 */
public final class NioTcpSocket extends Socket {

  private final PeerTcpSource source;
  private volatile SocketChannel channel;
  private volatile int soTimeoutMillis;
  private volatile boolean closed;
  private volatile Selector readSelector; // used by the reading thread only
  private volatile Selector writeSelector; // used under writeLock only
  private final Object writeLock = new Object();
  private final InputStream in = new Input();
  private final OutputStream out = new Output();

  /** An unconnected socket; {@link #connect(SocketAddress, int)} makes the connection. */
  public NioTcpSocket() {
    this(PeerTcpSource.configured());
  }

  NioTcpSocket(PeerTcpSource source) {
    this.source = source;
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
    if (channel != null) {
      throw new SocketException("Already connected");
    }
    if (closed) {
      throw new SocketException("Socket is closed");
    }
    SocketChannel opened = SocketChannel.open();
    try {
      // the connect waits as long as a plain socket's does (blocking, with the timeout), then the channel goes non-blocking
      source.bind(opened.socket(), address);
      opened.socket().connect(address, timeout);
      opened.configureBlocking(false);
    } catch (IOException | RuntimeException e) {
      try {
        opened.close();
      } catch (IOException ignored) {
        // never opened
      }
      throw e;
    }
    channel = opened;
    if (closed) { // closed while connecting
      opened.close();
      throw new SocketException("Socket is closed");
    }
  }

  private SocketChannel connected() throws SocketException {
    SocketChannel c = channel;
    if (closed) {
      throw new SocketException("Socket is closed");
    }
    if (c == null) {
      throw new SocketException("Socket is not connected");
    }
    return c;
  }

  @Override
  public InputStream getInputStream() throws IOException {
    connected();
    return in;
  }

  @Override
  public OutputStream getOutputStream() throws IOException {
    connected();
    return out;
  }

  /**
   * Read from the connection into a buffer, at the buffer's position, up to its limit: what is there, at least one byte,
   * waiting for the first for as long as the read timeout says.
   *
   * @param dst where the bytes go (a direct buffer to avoid every copy)
   * @return the number of bytes read, at least 1, or -1 at the end of the stream
   * @throws SocketTimeoutException if nothing arrived within the timeout
   * @throws IOException if reading failed or the socket was closed
   */
  public int readDirect(ByteBuffer dst) throws IOException {
    if (!dst.hasRemaining()) {
      return 0;
    }
    ByteBuffer held = ahead;
    if (held != null) {
      connected();
      int n = Math.min(dst.remaining(), held.remaining());
      dst.put(dst.position(), held, held.position(), n).position(dst.position() + n);
      held.position(held.position() + n);
      giveBackWhenEmpty(held);
      return n;
    }
    return readChannel(dst);
  }

  private int readChannel(ByteBuffer dst) throws IOException {
    SocketChannel c = connected();
    int timeout = soTimeoutMillis;
    long deadline = timeout > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout) : Long.MAX_VALUE;
    try {
      while (true) {
        int n = c.read(dst);
        if (n != 0) {
          return n;
        }
        awaitReadable(c, deadline);
      }
    } catch (ClosedChannelException e) {
      throw new SocketException("Socket closed");
    }
  }

  private void awaitReadable(SocketChannel c, long deadline) throws IOException {
    long left = deadline - System.nanoTime();
    if (left <= 0) {
      throw new SocketTimeoutException("Read timed out");
    }
    long millis = deadline == Long.MAX_VALUE ? 0 : Math.max(1, TimeUnit.NANOSECONDS.toMillis(left));
    try {
      Selector selector = readSelector;
      if (selector == null) {
        selector = Selector.open();
        readSelector = selector;
        c.register(selector, SelectionKey.OP_READ);
      }
      selector.select(millis);
      selector.selectedKeys().clear();
    } catch (java.nio.channels.ClosedSelectorException e) {
      throw new SocketException("Socket closed");
    }
    if (Thread.currentThread().isInterrupted()) {
      throw new java.io.InterruptedIOException("Interrupted while reading");
    }
    if (closed) {
      throw new SocketException("Socket closed");
    }
  }

  // What came with the bytes asked for: the rest of this block and the ones after it, taken from the system with one call.
  // Used by the reading thread only, and never null and empty; an idle connection holds no buffer.
  private ByteBuffer ahead;

  private int readHeap(byte[] b, int off, int len) throws IOException {
    java.util.Objects.checkFromIndexSize(off, len, b.length);
    if (len == 0) {
      return 0;
    }
    ByteBuffer held = ahead;
    if (held != null) {
      connected();
    } else {
      SocketChannel c = connected();
      int timeout = soTimeoutMillis;
      long deadline = timeout > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout) : Long.MAX_VALUE;
      while (held == null) {
        ByteBuffer buffer = ReadBuffers.take();
        int n = 0;
        try {
          n = c.read(buffer);
        } catch (ClosedChannelException e) {
          throw new SocketException("Socket closed");
        } finally {
          if (n <= 0) {
            ReadBuffers.giveBack(buffer); // before the wait: hundreds of quiet peers need no memory for this
          }
        }
        if (n < 0) {
          return -1;
        }
        if (n == 0) {
          awaitReadable(c, deadline);
        } else {
          held = buffer.flip();
          ahead = held;
        }
      }
    }
    int n = Math.min(len, held.remaining());
    held.get(b, off, n);
    giveBackWhenEmpty(held);
    return n;
  }

  private void giveBackWhenEmpty(ByteBuffer held) {
    if (!held.hasRemaining()) {
      ahead = null;
      ReadBuffers.giveBack(held);
    }
  }

  /** Buffers for the reads into arrays, shared by all connections; the one used last, still in the CPU's cache, goes first. */
  private static final class ReadBuffers {
    private static final int SIZE = 64 * 1024; // four blocks
    private static final int KEPT = 32;
    private static final java.util.concurrent.LinkedBlockingDeque<ByteBuffer> FREE =
        new java.util.concurrent.LinkedBlockingDeque<>(KEPT);

    static ByteBuffer take() {
      ByteBuffer b = FREE.pollFirst();
      return b != null ? b : ByteBuffer.allocateDirect(SIZE);
    }

    static void giveBack(ByteBuffer b) {
      FREE.offerFirst(b.clear()); // with enough kept, this one is left to the collector
    }
  }

  private void write(byte[] b, int off, int len) throws IOException {
    java.util.Objects.checkFromIndexSize(off, len, b.length);
    SocketChannel c = connected();
    ByteBuffer src = ByteBuffer.wrap(b, off, len);
    synchronized (writeLock) {
      try {
        while (src.hasRemaining()) {
          if (c.write(src) == 0) {
            awaitWritable(c);
          }
        }
      } catch (ClosedChannelException e) {
        throw new SocketException("Socket closed");
      } catch (java.io.InterruptedIOException e) {
        if (src.position() > off) {
          close(); // half a message went out: nothing that follows it could be understood
        }
        throw e;
      }
    }
  }

  private void awaitWritable(SocketChannel c) throws IOException {
    try {
      Selector selector = writeSelector;
      if (selector == null) {
        selector = Selector.open();
        writeSelector = selector;
        c.register(selector, SelectionKey.OP_WRITE);
      }
      selector.select(1000);
      selector.selectedKeys().clear();
    } catch (java.nio.channels.ClosedSelectorException e) {
      throw new SocketException("Socket closed");
    }
    if (Thread.currentThread().isInterrupted()) { // select returns at once from now on: waiting on is a busy loop
      throw new java.io.InterruptedIOException("Interrupted while writing");
    }
    if (closed) {
      throw new SocketException("Socket closed");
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
    SocketChannel c = channel;
    return c != null && c.isConnected();
  }

  @Override
  public boolean isClosed() {
    return closed;
  }

  @Override
  public boolean isBound() {
    return channel != null;
  }

  @Override
  public InetAddress getInetAddress() {
    return remote() instanceof InetSocketAddress a ? a.getAddress() : null;
  }

  @Override
  public int getPort() {
    return remote() instanceof InetSocketAddress a ? a.getPort() : 0;
  }

  @Override
  public SocketAddress getRemoteSocketAddress() {
    return remote();
  }

  private SocketAddress remote() {
    SocketChannel c = channel;
    try {
      return c == null ? null : c.getRemoteAddress();
    } catch (IOException e) {
      return null;
    }
  }

  @Override
  public InetAddress getLocalAddress() {
    SocketChannel c = channel;
    try {
      return c != null && c.getLocalAddress() instanceof InetSocketAddress a ? a.getAddress() : InetAddress.getLoopbackAddress();
    } catch (IOException e) {
      return InetAddress.getLoopbackAddress();
    }
  }

  @Override
  public int getLocalPort() {
    SocketChannel c = channel;
    try {
      return c != null && c.getLocalAddress() instanceof InetSocketAddress a ? a.getPort() : -1;
    } catch (IOException e) {
      return -1;
    }
  }

  @Override
  public SocketAddress getLocalSocketAddress() {
    SocketChannel c = channel;
    try {
      return c == null ? null : c.getLocalAddress();
    } catch (IOException e) {
      return null;
    }
  }

  @Override
  public void setTcpNoDelay(boolean on) throws SocketException {
    option(StandardSocketOptions.TCP_NODELAY, on);
  }

  @Override
  public void setKeepAlive(boolean on) throws SocketException {
    option(StandardSocketOptions.SO_KEEPALIVE, on);
  }

  @Override
  public void setReceiveBufferSize(int size) throws SocketException {
    option(StandardSocketOptions.SO_RCVBUF, size);
  }

  @Override
  public void setSendBufferSize(int size) throws SocketException {
    option(StandardSocketOptions.SO_SNDBUF, size);
  }

  private <T> void option(java.net.SocketOption<T> name, T value) throws SocketException {
    SocketChannel c = channel;
    if (c == null) {
      return;
    }
    try {
      c.setOption(name, value);
    } catch (IOException e) {
      throw new SocketException(e.getMessage());
    }
  }

  @Override
  public void shutdownOutput() throws IOException {
    SocketChannel c = channel;
    if (c != null && !closed) {
      c.shutdownOutput();
    }
  }

  @Override
  public void shutdownInput() throws IOException {
    SocketChannel c = channel;
    if (c != null && !closed) {
      c.shutdownInput();
    }
  }

  @Override
  public void close() throws IOException {
    if (closed) {
      return;
    }
    closed = true;
    SocketChannel c = channel;
    try {
      if (c != null) {
        c.close();
      }
    } finally {
      closeSelector(readSelector);
      closeSelector(writeSelector);
    }
  }

  private static void closeSelector(Selector s) {
    if (s != null) {
      try {
        s.close();
      } catch (IOException ignored) {
        // closing
      }
    }
  }

  @Override
  public String toString() {
    SocketChannel c = channel;
    return "NioTcpSocket[" + (c == null ? "unconnected" : remote()) + "]";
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
      return readHeap(b, off, len);
    }

    @Override
    public int available() throws IOException {
      return 0;
    }

    @Override
    public void close() throws IOException {
      NioTcpSocket.this.close();
    }
  }

  private final class Output extends OutputStream {

    @Override
    public void write(int b) throws IOException {
      NioTcpSocket.this.write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      NioTcpSocket.this.write(b, off, len);
    }

    @Override
    public void close() throws IOException {
      NioTcpSocket.this.close();
    }
  }
}
