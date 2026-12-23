package com.example.jtorrent.peer;

import com.example.jtorrent.scheduler.BandwidthLimiter;
import com.example.jtorrent.net.NioTcpSocket;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import com.example.jtorrent.encryption.EncryptionMode;
import com.example.jtorrent.encryption.MseHandshake;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TCP connection to a BitTorrent peer.
 */
public class PeerConnection implements AutoCloseable {

  private static final String PROTOCOL = "BitTorrent protocol";
  private static final int HANDSHAKE_SIZE = 68;

  private final byte[] infoHash;
  private final byte[] localPeerId;
  private Socket socket;
  /** The stream of the socket itself; {@code in} is another one (Noise, MSE) when the bytes are not read as they are. */
  private InputStream plainIn;
  private java.util.List<java.util.function.Supplier<Socket>> transports = java.util.List.of(Socket::new);
  private final java.util.concurrent.locks.ReentrantLock sendLock = new java.util.concurrent.locks.ReentrantLock();
  private com.example.jtorrent.identity.NodeIdentity noiseIdentity;
  private byte[] noiseExpected;
  private volatile boolean punched;
  private final byte[] receiveHeader = new byte[4];
  private volatile byte[] remoteNodeId;
  private volatile boolean encrypted;
  private EncryptionMode encryptionMode = EncryptionMode.DISABLED;
  private InputStream in;
  private OutputStream out;
  private byte[] remotePeerId;
  private final AtomicBoolean connected = new AtomicBoolean(false);
  private final AtomicBoolean handshakeComplete = new AtomicBoolean(false);
  private final CopyOnWriteArrayList<MessageListener> listeners = new CopyOnWriteArrayList<>();

  private final AtomicBoolean amChoking = new AtomicBoolean(true);
  private final AtomicBoolean amInterested = new AtomicBoolean(false);
  private final AtomicBoolean peerChoking = new AtomicBoolean(true);
  private final AtomicBoolean peerInterested = new AtomicBoolean(false);
  private final Object bitfieldLock = new Object();
  private java.util.BitSet peerBitfield = null;
  private volatile long bitfieldRevision;
  private int peerPieces;
  private volatile boolean peerIsSeeder = false;
  private volatile int totalPieces = 0;

  // Bandwidth limiter for rate limiting (optional)
  private BandwidthLimiter bandwidthLimiter = null;
  private String socketId = null; // Identifier for bandwidth tracking

  /**
   * Create a peer connection.
   *
   * @param infoHash    the 20-byte info hash
   * @param localPeerId the local 20-byte peer ID
   */
  private volatile java.util.function.LongSupplier clock = System::currentTimeMillis;
  private volatile long lastSentAt = System.currentTimeMillis();
  private volatile long lastReceivedAt = lastSentAt;

  public PeerConnection(byte[] infoHash, byte[] localPeerId) {
    if (infoHash == null || infoHash.length != 20) {
      throw new IllegalArgumentException("Info hash must be 20 bytes");
    }
    if (localPeerId == null || localPeerId.length != 20) {
      throw new IllegalArgumentException("Peer ID must be 20 bytes");
    }
    this.infoHash = infoHash.clone();
    this.localPeerId = localPeerId.clone();
  }

  /**
   * Add a message listener.
   *
   * @param listener the listener
   */
  /**
   * When anything was last sent on this connection.
   *
   * @return clock milliseconds
   */
  public long getLastSentAt() {
    return lastSentAt;
  }

  /**
   * When anything was last received on this connection.
   *
   * @return clock milliseconds
   */
  public long getLastReceivedAt() {
    return lastReceivedAt;
  }

  /**
   * Use another time source for the activity timestamps (tests inject a fake clock). Both timestamps restart at "now".
   *
   * @param clock milliseconds
   */
  public void setClock(java.util.function.LongSupplier clock) {
    this.clock = clock;
    this.lastSentAt = clock.getAsLong();
    this.lastReceivedAt = this.lastSentAt;
  }

  public void addListener(MessageListener listener) {
    listeners.add(listener);
  }

  /**
   * Connect to a remote peer.
   *
   * @param address the peer address
   * @param timeout connection timeout in milliseconds
   * @throws IOException if connection fails
   */
  public void connect(InetSocketAddress address, int timeout) throws IOException {
    connect(address, timeout, 0); // No retries by default
  }

  /**
   * Connect to a remote peer with retry logic.
   *
   * @param address    the peer address
   * @param timeout    connection timeout in milliseconds
   * @param maxRetries maximum number of retries (3 recommended for metadata
   *                   exchange)
   * @throws IOException if all connection attempts fail
   */
  public void connect(InetSocketAddress address, int timeout, int maxRetries) throws IOException {
    IOException lastException = null;
    int attempts = 0;
    int maxAttempts = 1 + Math.max(0, maxRetries);

    while (attempts < maxAttempts) {
      try {
        openSocket(address, timeout);
        if (noiseIdentity != null) {
          startNoise();
        } else if (encryptionMode != EncryptionMode.DISABLED) {
          negotiateEncryption(address, timeout);
        }
        return; // Success!

      } catch (java.net.ConnectException | java.net.SocketTimeoutException e) {
        lastException = e;
        attempts++;

        // Close the failed socket
        try {
          if (socket != null && !socket.isClosed()) {
            socket.close();
          }
        } catch (IOException ignored) {
          // Ignore close errors
        }
        socket = null;

        if (attempts < maxAttempts) {
          // Exponential backoff: 500ms, 1s, 2s
          int backoffMs = 500 * (1 << (attempts - 1));
          try {
            Thread.sleep(backoffMs);
          } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("Connection interrupted during retry backoff", ie);
          }
        }
      }
    }

    // All attempts failed
    throw new IOException("Failed to connect after " + attempts + " attempts", lastException);
  }

  /**
   * Dial over these transports, in order, until one connects (set before {@link #connect}); TCP by default.
   *
   * @param factories each makes an unconnected socket: a TCP {@link Socket} or a uTP one
   */
  public void useTransports(java.util.List<java.util.function.Supplier<Socket>> factories) {
    this.transports = java.util.List.copyOf(factories);
  }

  /**
   * Whether the connection runs over uTP.
   *
   * @return true for uTP, false for TCP
   */
  public boolean isUtp() {
    return socket instanceof com.example.jtorrent.utp.UtpSocket;
  }

  private void openSocket(InetSocketAddress address, int timeout) throws IOException {
    if (transports.isEmpty()) {
      throw new IOException("No transport to reach " + address + " with");
    }
    // a relayed peer's made-up address is reached through a relay only; every other address through TCP and uTP only
    boolean relayed = com.example.jtorrent.net.RelaySocket.isRelayAddress(address);
    java.util.List<java.util.function.Supplier<Socket>> usable = transports.stream()
        .filter(t -> (t instanceof com.example.jtorrent.net.RelayTransport) == relayed).toList();
    if (usable.isEmpty()) {
      throw new IOException("No transport to reach " + address + " with");
    }
    adopt(usable.size() == 1 ? dial(usable.get(0), address, timeout) : race(usable, address, timeout), timeout);
  }

  private void adopt(Socket opened, int timeout) throws IOException {
    socket = opened;
    socket.setSoTimeout(timeout);
    in = socket.getInputStream();
    plainIn = in;
    out = socket.getOutputStream();
    connected.set(true);
  }

  /**
   * Use a connection that was made some other way (a hole punch) instead of dialling; the Noise handshake runs on it as
   * on any outgoing connection.
   *
   * @param opened the connected socket
   * @param timeout the socket timeout in milliseconds
   * @param punched whether it came from a hole punch
   * @throws IOException if the handshake fails
   */
  public void connectOver(Socket opened, int timeout, boolean punched) throws IOException {
    this.punched = punched;
    adopt(opened, timeout);
    if (noiseIdentity != null) {
      startNoise();
    }
  }

  /**
   * How this connection reaches the peer.
   *
   * @return the kind of path; direct IPv4 before a connection is open
   */
  public com.example.jtorrent.net.PathKind pathKind() {
    Socket current = socket;
    return current == null ? com.example.jtorrent.net.PathKind.DIRECT_IPV4
        : com.example.jtorrent.net.PathKind.of(current, punched);
  }

  private static Socket dial(java.util.function.Supplier<Socket> transport, InetSocketAddress address, int timeout)
      throws IOException {
    Socket candidate = transport.get();
    try {
      candidate.connect(address, timeout);
      return candidate;
    } catch (IOException | RuntimeException e) {
      closeQuietly(candidate);
      throw e;
    }
  }

  /**
   * Try every transport at once (TCP and uTP: a path a NAT or firewall blocks can hang for the whole timeout) and keep
   * the first that connects; a path that connects later is closed.
   */
  /** How long each later transport waits before it is tried, so that the first one wins when it works. */
  static final int TRANSPORT_HEAD_START_MS = 250;

  private Socket race(java.util.List<java.util.function.Supplier<Socket>> transports, InetSocketAddress address,
      int timeout) throws IOException {
    java.util.concurrent.CompletableFuture<Socket> first = new java.util.concurrent.CompletableFuture<>();
    java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicReference<IOException> last = new java.util.concurrent.atomic.AtomicReference<>();
    int order = 0;
    for (java.util.function.Supplier<Socket> transport : transports) {
      // The first transport (TCP) starts at once; each later one (uTP) waits a little, so when TCP works it wins:
      // TCP carries bulk data faster than uTP, which backs off to stay out of the way of other traffic. uTP still
      // connects within a quarter of a second when TCP is blocked, which is what hole punching and uTP-only peers need.
      long head = order++ * (long) TRANSPORT_HEAD_START_MS;
      Thread.ofVirtual().name("dial-" + address).start(() -> {
        try {
          if (head > 0 && !first.isDone()) {
            try {
              first.get(head, java.util.concurrent.TimeUnit.MILLISECONDS);
              return; // another transport already connected
            } catch (java.util.concurrent.TimeoutException e) {
              // TCP did not connect in time: try this one as well
            } catch (java.util.concurrent.ExecutionException e) {
              // every earlier path failed: this one is the last hope
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return;
            }
          }
          Socket connected = dial(transport, address, timeout);
          if (!first.complete(connected)) {
            closeQuietly(connected);
          }
        } catch (IOException | RuntimeException e) {
          last.set(e instanceof IOException io ? io : new IOException(e.getMessage(), e));
          if (failures.incrementAndGet() == transports.size()) {
            first.completeExceptionally(last.get());
          }
        }
      });
    }
    try {
      return first.get(2L * timeout + 5_000, java.util.concurrent.TimeUnit.MILLISECONDS);
    } catch (java.util.concurrent.ExecutionException e) {
      throw last.get() != null ? last.get() : new IOException("Could not connect to " + address, e.getCause());
    } catch (java.util.concurrent.TimeoutException e) {
      throw new java.net.SocketTimeoutException("No transport connected to " + address);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while connecting to " + address, e);
    }
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // it never opened
    }
  }

  /**
   * Run the Message Stream Encryption handshake on the new connection. With ENABLED a peer that does not understand it
   * (it closes the connection) is dialled again in plaintext; with FORCED that is a failure.
   */
  private void negotiateEncryption(InetSocketAddress address, int timeout) throws IOException {
    try {
      MseHandshake.Channel channel = MseHandshake.initiate(in, out, infoHash, encryptionMode);
      in = channel.in();
      out = channel.out();
      encrypted = channel.encrypted();
    } catch (IOException e) {
      connected.set(false);
      try {
        socket.close();
      } catch (IOException ignored) {
        // already closed
      }
      if (encryptionMode == EncryptionMode.FORCED) {
        throw new IOException("Encrypted connection to " + address + " failed: " + e.getMessage(), e);
      }
      openSocket(address, timeout);
    }
  }

  /**
   * Connect to a PeerNexus node over the Noise channel instead of plaintext or MSE (set before {@link #connect}): the
   * handshake proves the other side is the given node, and there is no fallback.
   *
   * @param me this node
   * @param expectedNodeId the node the other side must be (from the link), or null to learn who it is
   */
  public void useNoise(com.example.jtorrent.identity.NodeIdentity me, byte[] expectedNodeId) {
    this.noiseIdentity = me;
    this.noiseExpected = expectedNodeId == null ? null : expectedNodeId.clone();
  }

  private void startNoise() throws IOException {
    try {
      com.example.jtorrent.noise.NoiseChannel.Channel channel = com.example.jtorrent.noise.NoiseChannel.initiate(in,
          out, noiseIdentity, noiseExpected, com.example.jtorrent.noise.NoiseChannel.Options.defaults());
      in = channel.in();
      out = channel.out();
      encrypted = true;
      remoteNodeId = channel.remoteNodeId();
    } catch (IOException e) {
      connected.set(false);
      try {
        socket.close();
      } catch (IOException ignored) {
        // already closed
      }
      throw e;
    }
  }

  /**
   * The other side's NodeId when the connection runs over the Noise channel.
   *
   * @return the NodeId, or null for a plaintext or MSE connection
   */
  public byte[] remoteNodeId() {
    return remoteNodeId == null ? null : remoteNodeId.clone();
  }

  /**
   * Whether the connection runs over the Noise channel.
   *
   * @return true after a Noise handshake
   */
  public boolean isNoise() {
    return remoteNodeId != null;
  }

  /**
   * Choose whether outgoing connections negotiate Message Stream Encryption (set before {@link #connect}).
   *
   * @param mode DISABLED, ENABLED (encrypt, fall back to plaintext) or FORCED
   */
  public void setEncryptionMode(EncryptionMode mode) {
    this.encryptionMode = mode == null ? EncryptionMode.DISABLED : mode;
  }

  /**
   * Whether the connection is RC4 encrypted.
   *
   * @return true after a successful encrypted handshake
   */
  public boolean isEncrypted() {
    return encrypted;
  }

  /**
   * Update the socket read timeout.
   *
   * @param timeoutMs the new socket read timeout in milliseconds
   * @throws IOException if setting timeout fails
   */
  public void setSocketTimeout(int timeoutMs) throws IOException {
    if (socket != null && !socket.isClosed()) {
      socket.setSoTimeout(timeoutMs);
    }
  }

  /**
   * Accept a connection from a socket.
   *
   * @param acceptedSocket the accepted socket
   * @param timeout        socket timeout in milliseconds
   * @throws IOException if setup fails
   */
  public void accept(Socket acceptedSocket, int timeout) throws IOException {
    accept(acceptedSocket, acceptedSocket.getInputStream(), acceptedSocket.getOutputStream(), false, timeout);
  }

  /**
   * Accept a connection whose streams the listener has already negotiated (and possibly decrypted).
   *
   * @param acceptedSocket the accepted socket
   * @param input the stream to read from
   * @param output the stream to write to
   * @param isEncrypted whether the streams are RC4 encrypted
   * @param timeout socket timeout in milliseconds
   * @throws IOException if setup fails
   */
  public void accept(Socket acceptedSocket, InputStream input, OutputStream output, boolean isEncrypted,
      int timeout) throws IOException {
    this.socket = acceptedSocket;
    this.punched = com.example.jtorrent.net.PunchedSockets.isMarked(acceptedSocket);
    socket.setSoTimeout(timeout);
    // a peer that downloads from here sends 17 bytes for each block: many of them are read at once
    in = new java.io.BufferedInputStream(input, 1024);
    out = output;
    encrypted = isEncrypted;
    connected.set(true);
  }

  /**
   * Perform the BitTorrent handshake.
   *
   * @throws IOException if handshake fails
   */
  public void handshake() throws IOException {
    handshake(null);
  }

  /**
   * Perform the handshake when the remote side's handshake was already read (by the shared listener, which needs the
   * info hash to find the torrent).
   *
   * @param alreadyReceived the 68 bytes the peer sent, or null to read them now
   * @throws IOException if handshake fails
   */
  public void handshake(byte[] alreadyReceived) throws IOException {
    if (!connected.get()) {
      throw new IOException("Not connected");
    }

    // Send handshake
    byte[] handshakeOut = buildHandshake();
    out.write(handshakeOut);
    out.flush();

    // Receive handshake
    byte[] handshakeIn = alreadyReceived;
    if (handshakeIn == null) {
      handshakeIn = new byte[HANDSHAKE_SIZE];
      readFully(in, handshakeIn);
    }

    // Validate handshake
    validateHandshake(handshakeIn);

    handshakeComplete.set(true);

    // Notify listeners
    for (MessageListener listener : listeners) {
      listener.onHandshakeComplete(remotePeerId);
    }
  }

  /**
   * Build the handshake message.
   *
   * @return handshake bytes
   */
  private byte[] buildHandshake() {
    ByteBuffer buf = ByteBuffer.allocate(HANDSHAKE_SIZE);
    buf.put((byte) PROTOCOL.length());
    buf.put(PROTOCOL.getBytes(StandardCharsets.US_ASCII));

    // Reserved bytes - set bit 20 (extension protocol support, BEP-10)
    byte[] reserved = new byte[8];
    reserved[5] = (byte) 0x10; // Bit 43 from the left = bit 20 from the right
    buf.put(reserved);

    buf.put(infoHash);
    buf.put(localPeerId);
    return buf.array();
  }

  /**
   * Validate the received handshake.
   *
   * @param handshake the received handshake
   * @throws IOException if validation fails
   */
  private byte[] peerReservedBytes;
  private boolean peerSupportsExtensions = false;

  private void validateHandshake(byte[] handshake) throws IOException {
    ByteBuffer buf = ByteBuffer.wrap(handshake);

    // Check protocol string length
    int protocolLen = buf.get() & 0xFF;
    if (protocolLen != PROTOCOL.length()) {
      throw new IOException("Invalid protocol string length: " + protocolLen);
    }

    // Check protocol string
    byte[] protocolBytes = new byte[protocolLen];
    buf.get(protocolBytes);
    String protocol = new String(protocolBytes, StandardCharsets.US_ASCII);
    if (!PROTOCOL.equals(protocol)) {
      throw new IOException("Invalid protocol: " + protocol);
    }

    // Read reserved bytes and check for extension support
    peerReservedBytes = new byte[8];
    buf.get(peerReservedBytes);
    peerSupportsExtensions = (peerReservedBytes[5] & 0x10) != 0;

    // Check info hash
    byte[] remoteInfoHash = new byte[20];
    buf.get(remoteInfoHash);
    if (!Arrays.equals(infoHash, remoteInfoHash)) {
      throw new IOException("Info hash mismatch");
    }

    // Get remote peer ID
    remotePeerId = new byte[20];
    buf.get(remotePeerId);
    if (Arrays.equals(remotePeerId, localPeerId)) {
      // our own address came back from the DHT or a tracker: this "peer" is us
      throw new IOException("Connected to ourselves");
    }
  }

  /**
   * Send a message to the peer.
   *
   * @param message the message to send
   * @throws IOException if sending fails
   */
  public void send(Message message) throws IOException {
    if (!connected.get()) {
      throw new IOException("Not connected");
    }
    if (!handshakeComplete.get()) {
      throw new IOException("Handshake not complete");
    }

    // one message at a time: the upload thread writes a piece in the chunks the limiter allows while other threads
    // send HAVEs and keep-alives, and their bytes must never land in the middle of it
    sendLock.lock();
    try {
      writeLimited(message.wireBytes());
    } finally {
      sendLock.unlock();
    }
    lastSentAt = clock.getAsLong();
    afterSending(message);
  }

  /**
   * Send several small messages with one write: a pipeline is filled with one packet instead of one for each request.
   *
   * @param messages the messages, in order
   * @throws IOException if sending fails; the peer may then have some of them
   */
  public void sendAll(java.util.List<Message> messages) throws IOException {
    if (messages.size() == 1) {
      send(messages.get(0));
      return;
    }
    if (messages.isEmpty()) {
      return;
    }
    if (!connected.get()) {
      throw new IOException("Not connected");
    }
    if (!handshakeComplete.get()) {
      throw new IOException("Handshake not complete");
    }
    java.io.ByteArrayOutputStream frames = new java.io.ByteArrayOutputStream(messages.size() * 17);
    for (Message message : messages) {
      frames.writeBytes(message.wireBytes());
    }
    sendLock.lock();
    try {
      writeLimited(frames.toByteArray());
    } finally {
      sendLock.unlock();
    }
    lastSentAt = clock.getAsLong();
    messages.forEach(this::afterSending);
  }

  /** Write within the upload cap. Called with the send lock held. */
  private void writeLimited(byte[] data) throws IOException {
    // Apply the upload cap: write in the chunks the limiter allows, waiting for tokens between them
    if (bandwidthLimiter != null && socketId != null) {
      int offset = 0;
      while (offset < data.length) {
        long allowed;
        try {
          allowed = bandwidthLimiter.acquireUpload(socketId, data.length - offset);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("Interrupted while waiting for bandwidth", e);
        }
        int chunkSize = (int) Math.min(allowed, data.length - offset);
        out.write(data, offset, chunkSize);
        offset += chunkSize;
      }
    } else {
      // No bandwidth limiting - send directly
      out.write(data);
    }

    out.flush();
  }

  private void afterSending(Message message) {
    // Update state based on message type
    switch (message.type()) {
      case Message.CHOKE:
        amChoking.set(true);
        break;
      case Message.UNCHOKE:
        amChoking.set(false);
        break;
      case Message.INTERESTED:
        amInterested.set(true);
        break;
      case Message.NOT_INTERESTED:
        amInterested.set(false);
        break;
      default:
        break;
    }
  }

  /**
   * Receive a single message from the peer.
   *
   * @return the received message, or null if no complete message available
   *         (timeout)
   * @throws IOException if receiving fails
   */
  public Message receive() throws IOException {
    if (!connected.get()) {
      throw new IOException("Not connected");
    }
    if (!handshakeComplete.get()) {
      throw new IOException("Handshake not complete");
    }

    try {
      // Read length prefix (4 bytes) into a buffer that lives as long as the connection (one thread receives)
      byte[] lengthBytes = receiveHeader;
      readFullyWithBandwidth(lengthBytes, 0, 4);

      int length = ByteBuffer.wrap(lengthBytes).getInt();
      lastReceivedAt = clock.getAsLong();

      if (length == 0) {
        // Keep-alive
        return new Message(Message.KEEP_ALIVE);
      }

      // Sanity check: reasonable message length (max 1MB for safety)
      if (length < 0 || length > 1_048_576) {
        throw new IOException("Invalid message length: " + length + " (stream out of sync)");
      }

      // Read the type and the payload in one call (a relayed stream is slow per call) into the array the message will
      // sit in: the block is not copied again. A block of a plain TCP connection goes straight into a direct buffer, which
      // the file is written from (and a piece hashed from): no array is made at all.
      Message message = null;
      if (length == BlockBuffers.FRAME && socket instanceof NioTcpSocket nio && in == plainIn) {
        ByteBuffer frame = Message.newDirectFrame();
        if (frame != null) {
          boolean ok = false;
          try {
            readFullyDirect(nio, frame, length);
            ok = true;
          } finally {
            if (!ok) {
              BlockBuffers.releaseDirect(frame);
            }
          }
          frame.flip();
          if (frame.get(0) == Message.PIECE) {
            message = Message.ofDirectFrame(frame);
          } else {
            // not a block after all (another message of the same length): an ordinary message
            byte[] bytes = new byte[length];
            frame.get(0, bytes);
            BlockBuffers.releaseDirect(frame);
            message = Message.ofFrame(bytes);
          }
        }
      }
      if (message == null) {
        byte[] frame = Message.newFrame(length);
        readFullyWithBandwidth(frame, 0, length);
        message = Message.ofPooledFrame(frame);
      }

      // Update state based on message type
      switch (message.type()) {
        case Message.CHOKE:
          peerChoking.set(true);
          break;
        case Message.UNCHOKE:
          peerChoking.set(false);
          break;
        case Message.INTERESTED:
          peerInterested.set(true);
          break;
        case Message.NOT_INTERESTED:
          peerInterested.set(false);
          break;
        default:
          break;
      }

      // Notify listeners
      try {
        for (MessageListener listener : listeners) {
          listener.onMessage(message);
        }
      } catch (RuntimeException e) {
        message.release();
        throw e;
      }

      return message;

    } catch (java.net.SocketTimeoutException e) {
      // Timeout is normal with short timeout settings
      return null;
    }
  }

  /**
   * Read data from input stream with bandwidth limiting support.
   * 
   * @param buffer the buffer to read into
   * @param offset the offset in buffer
   * @param length the number of bytes to read
   * @throws IOException if reading fails
   */
  private void readFullyWithBandwidth(byte[] buffer, int offset, int length) throws IOException {
    int totalRead = 0;

    while (totalRead < length) {
      int remaining = length - totalRead;

      // Apply the download cap: read no more than the limiter allows, waiting for tokens when it is empty
      if (bandwidthLimiter != null && socketId != null) {
        long allowed;
        try {
          allowed = bandwidthLimiter.acquireDownload(socketId, remaining);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("Interrupted while waiting for bandwidth", e);
        }
        int toRead = (int) Math.min(allowed, remaining);
        int bytesRead = in.read(buffer, offset + totalRead, toRead);

        if (bytesRead == -1) {
          throw new IOException("End of stream");
        }
        totalRead += bytesRead;
      } else {
        // No bandwidth limiting - read directly
        int bytesRead = in.read(buffer, offset + totalRead, remaining);
        if (bytesRead == -1) {
          throw new IOException("End of stream");
        }
        totalRead += bytesRead;
      }
    }
  }

  /**
   * Read length bytes into a direct buffer, from its start, with the same bandwidth limit as {@link #readFullyWithBandwidth}.
   * The buffer's position is at the length afterwards.
   */
  private void readFullyDirect(NioTcpSocket nio, ByteBuffer buffer, int length) throws IOException {
    buffer.clear().limit(length);
    while (buffer.hasRemaining()) {
      int remaining = buffer.remaining();
      int allowed = remaining;
      if (bandwidthLimiter != null && socketId != null) {
        try {
          allowed = (int) Math.min(bandwidthLimiter.acquireDownload(socketId, remaining), remaining);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("Interrupted while waiting for bandwidth", e);
        }
      }
      buffer.limit(buffer.position() + allowed);
      int n = nio.readDirect(buffer);
      buffer.limit(length);
      if (n < 0) {
        throw new IOException("End of stream");
      }
    }
  }

  /**
   * Start a receive loop that calls listeners for each message.
   * This method blocks until the connection is closed.
   */
  public void receiveLoop() {
    try {
      while (connected.get() && socket != null && !socket.isClosed()) {
        try {
          receive();
        } catch (SocketTimeoutException e) {
          // Continue loop on timeout
        }
      }
    } catch (IOException e) {
      notifyDisconnect(e.getMessage());
    }
  }

  /**
   * Read exactly the specified number of bytes.
   *
   * @param input  the input stream
   * @param buffer the buffer to fill
   * @throws IOException if reading fails
   */
  private void readFully(InputStream input, byte[] buffer) throws IOException {
    int offset = 0;
    while (offset < buffer.length) {
      int bytesRead = input.read(buffer, offset, buffer.length - offset);
      if (bytesRead == -1) {
        throw new IOException("End of stream");
      }
      offset += bytesRead;
    }
  }

  private void notifyDisconnect(String reason) {
    for (MessageListener listener : listeners) {
      listener.onDisconnect(reason);
    }
  }

  /**
   * Check if handshake is complete.
   *
   * @return true if complete
   */
  public boolean isHandshakeComplete() {
    return handshakeComplete.get();
  }

  /**
   * Check if connected.
   *
   * @return true if connected
   */
  public boolean isConnected() {
    return connected.get() && socket != null && !socket.isClosed();
  }

  /**
   * Get the remote peer ID.
   *
   * @return remote peer ID or null
   */
  public byte[] remotePeerId() {
    return remotePeerId != null ? remotePeerId.clone() : null;
  }

  /**
   * Get local peer ID.
   *
   * @return local peer ID
   */
  public byte[] localPeerId() {
    return localPeerId.clone();
  }

  /**
   * Get info hash.
   *
   * @return info hash
   */
  public byte[] infoHash() {
    return infoHash.clone();
  }

  /**
   * Check if the peer supports the extension protocol (BEP-10).
   *
   * @return true if peer supports extensions
   */
  public boolean peerSupportsExtensions() {
    return peerSupportsExtensions;
  }

  /**
   * Check if we are choking the peer.
   *
   * @return true if choking
   */
  public boolean amChoking() {
    return amChoking.get();
  }

  /**
   * Check if we are interested in the peer.
   *
   * @return true if interested
   */
  public boolean amInterested() {
    return amInterested.get();
  }

  /**
   * Check if peer is choking us.
   *
   * @return true if choking
   */
  public boolean peerChoking() {
    return peerChoking.get();
  }

  /**
   * Check if peer is interested in us.
   *
   * @return true if interested
   */
  public boolean peerInterested() {
    return peerInterested.get();
  }

  /** Changes only when the peer advertises a different set of pieces. */
  public long bitfieldRevision() {
    return bitfieldRevision;
  }

  /**
   * Get the peer's bitfield.
   *
   * @return peer bitfield or null if not received
   */
  public java.util.BitSet getPeerBitfield() {
    // a copy; to ask about one piece see peerHas
    synchronized (bitfieldLock) {
      return peerBitfield != null ? (java.util.BitSet) peerBitfield.clone() : null;
    }
  }

  /** Whether the peer has said that it has a piece. */
  public boolean peerHas(int pieceIndex) {
    synchronized (bitfieldLock) {
      return peerBitfield != null && peerBitfield.get(pieceIndex);
    }
  }

  /**
   * Set the peer's bitfield and check if they are a seeder.
   *
   * @param bitfield    the peer's bitfield
   * @param totalPieces total number of pieces in torrent
   */
  public void setPeerBitfield(java.util.BitSet bitfield, int totalPieces) {
    synchronized (bitfieldLock) {
      this.peerBitfield = bitfield != null ? (java.util.BitSet) bitfield.clone() : null;
      this.totalPieces = totalPieces;
      peerPieces = bitfield == null ? 0 : bitfield.cardinality();
      peerIsSeeder = bitfield != null && peerPieces == totalPieces;
      bitfieldRevision++;
    }
  }

  /**
   * Check if the peer is a seeder (has all pieces).
   *
   * @return true if peer is a seeder
   */
  public boolean isPeerSeeder() {
    return peerIsSeeder;
  }

  /**
   * Update peer bitfield after receiving a HAVE message.
   *
   * @param pieceIndex  the piece index the peer now has
   * @param totalPieces total number of pieces in torrent
   */
  public void updatePeerHasPiece(int pieceIndex, int totalPieces) {
    if (pieceIndex < 0 || pieceIndex >= totalPieces) {
      return;
    }
    synchronized (bitfieldLock) {
      if (peerBitfield == null) {
        peerBitfield = new java.util.BitSet(totalPieces);
      }
      this.totalPieces = totalPieces;
      if (!peerBitfield.get(pieceIndex)) {
        peerBitfield.set(pieceIndex);
        peerPieces++;
        bitfieldRevision++;
      }
      peerIsSeeder = peerPieces == totalPieces;
    }
  }

  /**
   * Set bandwidth limiter for rate limiting (Phase 1.1.3).
   * 
   * @param limiter  the bandwidth limiter
   * @param socketId unique socket identifier for tracking
   */
  public void setBandwidthLimiter(BandwidthLimiter limiter, String socketId) {
    this.bandwidthLimiter = limiter;
    this.socketId = socketId;
  }

  /**
   * Get the remote address of the connected peer.
   * 
   * @return the remote socket address, or null if not connected
   */
  public InetSocketAddress getRemoteAddress() {
    if (socket != null && socket.isConnected()) {
      return (InetSocketAddress) socket.getRemoteSocketAddress();
    }
    return null;
  }

  /**
   * Send an interested message to the peer.
   * 
   * @throws IOException if sending fails
   */
  public void sendInterested() throws IOException {
    send(new Message(Message.INTERESTED));
  }

  /**
   * Send a keep-alive message to the peer.
   * 
   * @throws IOException if sending fails
   */
  public void sendKeepAlive() throws IOException {
    send(new Message(Message.KEEP_ALIVE));
  }

  @Override
  public void close() {
    connected.set(false);

    if (socket != null) {
      try {
        socket.close();
      } catch (IOException e) {
        // Ignore
      }
    }
    notifyDisconnect("Connection closed");
  }
}
