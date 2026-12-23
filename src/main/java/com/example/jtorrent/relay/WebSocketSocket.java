package com.example.jtorrent.relay;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A socket whose bytes travel in WebSocket binary messages (RFC 6455), so a relay can be reached through proxies and
 * firewalls that only let web traffic out. Everything the other side sends is treated as hostile: the HTTP head, the
 * frame headers and the lengths are bounded and checked before any buffer is made.
 */
public final class WebSocketSocket extends Socket {

  /** The most one incoming WebSocket message may carry; relay frames are far smaller. */
  static final int MAX_MESSAGE = 128 * 1024;
  private static final int SEND_CHUNK = 60_000;
  private static final int MAX_HEAD = 8 * 1024;
  private static final int FLUSH_AT = 16 * 1024;
  private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final Socket raw;
  private final boolean client;
  private final DataInputStream rawIn;
  private final OutputStream rawOut;
  private final InetAddress forwarded;
  private final Object writeLock = new Object();
  private boolean closeSent;
  private final InputStream in = new MessageInputStream();
  private final OutputStream out = new MessageOutputStream();

  private WebSocketSocket(Socket raw, boolean client, DataInputStream rawIn, InetAddress forwarded)
      throws IOException {
    this.raw = raw;
    this.client = client;
    this.rawIn = rawIn;
    this.rawOut = raw.getOutputStream();
    this.forwarded = forwarded;
  }

  /**
   * Upgrade a connection that a node opened to us.
   *
   * @param raw the accepted socket (TLS already established when the relay serves wss)
   * @param trustForwardedFor believe the last X-Forwarded-For entry as the node's address
   * @return the WebSocket socket
   * @throws IOException if the request is not a valid upgrade; a short HTTP error has been sent
   */
  static WebSocketSocket server(Socket raw, boolean trustForwardedFor) throws IOException {
    return server(raw, trustForwardedFor, (path, from) -> null);
  }

  /**
   * Like {@link #server(Socket, boolean)}, but a plain GET that is not an upgrade gets the whole HTTP response that
   * {@code plain} makes for its path, when it makes one.
   *
   * @param raw the accepted socket (TLS already established for wss)
   * @param trustForwardedFor believe X-Forwarded-For
   * @param plain maps a request path and who asks to a complete HTTP response, or null for none
   * @return the WebSocket socket
   * @throws IOException if the request is not an upgrade (a plain answer may have been sent)
   */
  static WebSocketSocket server(Socket raw, boolean trustForwardedFor, 
      java.util.function.BiFunction<String, InetAddress, String> plain)
      throws IOException {
    DataInputStream in = new DataInputStream(new BufferedInputStream(raw.getInputStream()));
    Map<String, String> headers;
    try {
      headers = readHead(in, true);
    } catch (IOException e) {
      reject(raw);
      throw e;
    }
    String key = headers.get("sec-websocket-key");
    boolean valid = headers.getOrDefault("upgrade", "").toLowerCase(Locale.ROOT).contains("websocket")
        && headers.getOrDefault("connection", "").toLowerCase(Locale.ROOT).contains("upgrade")
        && "13".equals(headers.get("sec-websocket-version")) && key != null && keyIsValid(key);
    if (!valid) {
      InetAddress from = trustForwardedFor ? lastForwardedAddress(headers.get("x-forwarded-for")) : null;
      String answer = key == null
          ? plain.apply(headers.get(":request"), from == null ? raw.getInetAddress() : from) : null;
      if (answer != null) {
        try {
          raw.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
          raw.getOutputStream().flush();
        } catch (IOException ignored) {
          // the peer is gone
        }
        throw new IOException("Answered a plain request");
      }
      reject(raw);
      throw new IOException("Not a WebSocket upgrade");
    }
    String response = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
        + "Sec-WebSocket-Accept: " + accept(key) + "\r\n\r\n";
    raw.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
    raw.getOutputStream().flush();
    InetAddress forwarded = trustForwardedFor ? lastForwardedAddress(headers.get("x-forwarded-for")) : null;
    return new WebSocketSocket(raw, false, in, forwarded);
  }

  /**
   * Upgrade a connection that we opened to a relay.
   *
   * @param raw the connected socket (TLS already established for wss)
   * @param host the host for the Host header
   * @param path the request path
   * @param extraHeaders more request headers, for example from a proxy
   * @return the WebSocket socket
   * @throws IOException if the server does not switch protocols
   */
  static WebSocketSocket client(Socket raw, String host, String path, Map<String, String> extraHeaders)
      throws IOException {
    byte[] nonce = new byte[16];
    RANDOM.nextBytes(nonce);
    String key = Base64.getEncoder().encodeToString(nonce);
    StringBuilder request = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\nHost: ").append(host)
        .append("\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n")
        .append("Sec-WebSocket-Key: ").append(key).append("\r\n");
    for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
      request.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
    }
    request.append("\r\n");
    raw.getOutputStream().write(request.toString().getBytes(StandardCharsets.US_ASCII));
    raw.getOutputStream().flush();
    DataInputStream in = new DataInputStream(new BufferedInputStream(raw.getInputStream()));
    Map<String, String> headers = readHead(in, false);
    if (!"101".equals(headers.get(":status")) || !accept(key).equals(headers.get("sec-websocket-accept"))) {
      throw new IOException("The relay did not accept the WebSocket upgrade (" + headers.get(":status") + ")");
    }
    return new WebSocketSocket(raw, true, in, null);
  }

  private static boolean keyIsValid(String key) {
    try {
      return Base64.getDecoder().decode(key).length == 16;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /**
   * The answer to a client's key in the opening handshake.
   *
   * @param key the client's {@code Sec-WebSocket-Key}
   * @return the {@code Sec-WebSocket-Accept} value
   */
  public static String accept(String key) {
    try {
      return Base64.getEncoder().encodeToString(
          // RFC 6455 fixes SHA-1 for the opening handshake's accept key; it is not a security measure.
          MessageDigest.getInstance("SHA-1").digest((key + GUID).getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void reject(Socket raw) {
    try {
      raw.getOutputStream().write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
          .getBytes(StandardCharsets.US_ASCII));
      raw.getOutputStream().flush();
    } catch (IOException ignored) {
      // the peer is gone
    }
  }

  /** Read an HTTP head of at most {@value #MAX_HEAD} bytes; the first line is stored as :status or :request. */
  private static Map<String, String> readHead(DataInputStream in, boolean request) throws IOException {
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    int tail = 0;
    while (tail != 0x0D0A0D0A) {
      int b = in.read();
      if (b < 0) {
        throw new IOException("The connection ended inside the HTTP head");
      }
      if (head.size() >= MAX_HEAD) {
        throw new IOException("The HTTP head is too long");
      }
      head.write(b);
      tail = (tail << 8) | b;
    }
    String[] lines = head.toString(StandardCharsets.ISO_8859_1).split("\r\n");
    Map<String, String> headers = new HashMap<>();
    String[] first = lines[0].split(" ", 3);
    if (request) {
      if (first.length < 3 || !first[0].equals("GET")) {
        throw new IOException("Not a GET request");
      }
      headers.put(":request", first[1]);
    } else {
      if (first.length < 2) {
        throw new IOException("Not an HTTP response");
      }
      headers.put(":status", first[1]);
    }
    for (int i = 1; i < lines.length; i++) {
      int colon = lines[i].indexOf(':');
      if (colon > 0) {
        headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
            lines[i].substring(colon + 1).trim());
      }
    }
    return headers;
  }

  private static InetAddress lastForwardedAddress(String header) {
    if (header == null) {
      return null;
    }
    String[] parts = header.split(",");
    String last = parts[parts.length - 1].trim();
    if (last.isEmpty() || !last.matches("[0-9a-fA-F:.]+")) {
      return null;
    }
    try {
      return InetAddress.getByName(last);
    } catch (java.net.UnknownHostException e) {
      return null;
    }
  }

  @Override
  public InputStream getInputStream() {
    return in;
  }

  @Override
  public OutputStream getOutputStream() {
    return out;
  }

  @Override
  public InetAddress getInetAddress() {
    return forwarded != null ? forwarded : raw.getInetAddress();
  }

  @Override
  public int getPort() {
    return raw.getPort();
  }

  @Override
  public SocketAddress getRemoteSocketAddress() {
    return new InetSocketAddress(getInetAddress(), raw.getPort());
  }

  @Override
  public void setSoTimeout(int timeout) throws java.net.SocketException {
    raw.setSoTimeout(timeout);
  }

  @Override
  public int getSoTimeout() throws java.net.SocketException {
    return raw.getSoTimeout();
  }

  @Override
  public void setTcpNoDelay(boolean on) throws java.net.SocketException {
    raw.setTcpNoDelay(on);
  }

  @Override
  public boolean isClosed() {
    return raw.isClosed();
  }

  @Override
  public boolean isConnected() {
    return raw.isConnected();
  }

  @Override
  public void shutdownOutput() throws IOException {
    sendClose(1000);
    try {
      raw.shutdownOutput();
    } catch (UnsupportedOperationException e) {
      // TLS sockets say goodbye when they are closed
    }
  }

  @Override
  public void close() throws IOException {
    try {
      sendClose(1000);
    } finally {
      raw.close();
    }
  }

  private void sendClose(int code) {
    synchronized (writeLock) {
      if (closeSent || raw.isClosed()) {
        return;
      }
      closeSent = true;
      try {
        writeFrame(0x8, new byte[] {(byte) (code >> 8), (byte) code}, 0, 2);
      } catch (IOException ignored) {
        // the peer is gone, which is what the close frame was for
      }
    }
  }

  private void writeFrame(int opcode, byte[] data, int offset, int length) throws IOException {
    byte[] header = new byte[8];
    int n = 0;
    header[n++] = (byte) (0x80 | opcode);
    int maskBit = client ? 0x80 : 0;
    if (length < 126) {
      header[n++] = (byte) (maskBit | length);
    } else {
      header[n++] = (byte) (maskBit | 126);
      header[n++] = (byte) (length >> 8);
      header[n++] = (byte) length;
    }
    byte[] payload = null;
    if (client) {
      byte[] mask = new byte[4];
      RANDOM.nextBytes(mask);
      System.arraycopy(mask, 0, header, n, 4);
      n += 4;
      payload = new byte[length];
      for (int i = 0; i < length; i++) {
        payload[i] = (byte) (data[offset + i] ^ mask[i & 3]);
      }
    }
    synchronized (writeLock) {
      rawOut.write(header, 0, n);
      if (payload != null) {
        rawOut.write(payload, 0, length);
      } else {
        rawOut.write(data, offset, length);
      }
      rawOut.flush();
    }
  }

  private void fail(int code, String why) throws IOException {
    sendClose(code);
    throw new IOException("WebSocket protocol error: " + why);
  }

  /** Reads the payloads of successive binary messages as one stream. */
  private final class MessageInputStream extends InputStream {
    private byte[] current = new byte[0];
    private int position;
    private boolean ended;

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xFF;
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
      if (length == 0) {
        return 0;
      }
      while (position >= current.length) {
        if (ended || !nextMessage()) {
          ended = true;
          return -1;
        }
      }
      int n = Math.min(length, current.length - position);
      System.arraycopy(current, position, target, offset, n);
      position += n;
      return n;
    }

    /** Reads frames until a data message arrives; false when the other side closed. */
    private boolean nextMessage() throws IOException {
      while (true) {
        int b0 = rawIn.read();
        if (b0 < 0) {
          return false;
        }
        int b1 = rawIn.readUnsignedByte();
        int opcode = b0 & 0x0F;
        boolean fin = (b0 & 0x80) != 0;
        if ((b0 & 0x70) != 0) {
          fail(1002, "reserved bits set");
        }
        boolean masked = (b1 & 0x80) != 0;
        if (masked == client) {
          fail(1002, client ? "the server masked a frame" : "a node sent an unmasked frame");
        }
        long length = b1 & 0x7F;
        if (length == 126) {
          length = rawIn.readUnsignedShort();
        } else if (length == 127) {
          length = rawIn.readLong();
        }
        boolean control = opcode >= 8;
        if (length < 0 || length > MAX_MESSAGE || control && (length > 125 || !fin)) {
          fail(1009, "frame too large");
        }
        byte[] mask = new byte[4];
        if (masked) {
          rawIn.readFully(mask);
        }
        byte[] payload = new byte[(int) length];
        rawIn.readFully(payload);
        if (masked) {
          for (int i = 0; i < payload.length; i++) {
            payload[i] ^= mask[i & 3];
          }
        }
        switch (opcode) {
          case 0, 2 -> {
            current = payload;
            position = 0;
            return true;
          }
          case 8 -> {
            sendClose(1000);
            return false;
          }
          case 9 -> writeFrame(0xA, payload, 0, payload.length);
          case 10 -> {
            // an unsolicited pong is allowed and ignored
          }
          default -> fail(1003, "unsupported opcode " + opcode);
        }
      }
    }
  }

  /** Collects bytes and sends them as binary messages on every flush. */
  private final class MessageOutputStream extends OutputStream {
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

    @Override
    public synchronized void write(int b) throws IOException {
      pending.write(b);
      if (pending.size() >= FLUSH_AT) {
        flush();
      }
    }

    @Override
    public synchronized void write(byte[] data, int offset, int length) throws IOException {
      pending.write(data, offset, length);
      if (pending.size() >= FLUSH_AT) {
        flush();
      }
    }

    @Override
    public synchronized void flush() throws IOException {
      byte[] all = pending.toByteArray();
      pending.reset();
      int sent = 0;
      while (sent < all.length) {
        int chunk = Math.min(SEND_CHUNK, all.length - sent);
        writeFrame(0x2, all, sent, chunk);
        sent += chunk;
      }
    }
  }
}
