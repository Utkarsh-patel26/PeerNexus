package com.example.jtorrent.tracker;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * UDP tracker client implementation per BEP 15.
 */
public class UdpTrackerClient implements TrackerClient {

  private static final long PROTOCOL_ID = 0x41727101980L;
  private static final int ACTION_CONNECT = 0;
  private static final int ACTION_ANNOUNCE = 1;
  private static final int ACTION_ERROR = 3;

  private static final int CONNECT_REQUEST_SIZE = 16;
  private static final int CONNECT_RESPONSE_SIZE = 16;
  private static final int ANNOUNCE_REQUEST_SIZE = 98;
  private static final int ANNOUNCE_RESPONSE_MIN_SIZE = 20;

  // Each phase has its own two-attempt budget.
  private static final int MAX_ATTEMPTS = 2;
  private static final int MAX_PEERS = 1024;
  private static final int INITIAL_TIMEOUT_MS = 2000;

  private final URI trackerUri;
  private final SecureRandom random = new SecureRandom();

  private int connectTimeout = INITIAL_TIMEOUT_MS;
  private int readTimeout = INITIAL_TIMEOUT_MS;

  /**
   * Create a UDP tracker client.
   *
   * @param trackerUri the tracker URI (udp://host:port/announce)
   */
  public UdpTrackerClient(URI trackerUri) {
    this.trackerUri = trackerUri;
  }

  @Override
  public URI getTrackerUri() {
    return trackerUri;
  }

  @Override
  public void setConnectTimeout(int timeoutMs) {
    this.connectTimeout = timeoutMs;
  }

  @Override
  public void setReadTimeout(int timeoutMs) {
    this.readTimeout = timeoutMs;
  }

  @Override
  public AnnounceResponse announce(AnnounceRequest request) throws TrackerException {
    checkCancellation();
    TrackerClient.checkDestination(trackerUri);
    if (TrackerProxy.configured() != null) {
      throw new TrackerException("UDP disabled by tracker proxy. Use an HTTP or HTTPS tracker");
    }
    try (DatagramSocket socket = new DatagramSocket()) {
      InetAddress trackerAddress = InetAddress.getByName(trackerUri.getHost());
      int trackerPort = trackerUri.getPort();
      if (trackerPort == -1) {
        trackerPort = 6969; // Default UDP tracker port
      }

      // Pin both phases to the same remote endpoint and local route. A later announce
      // uses a new socket whose source address may have changed.
      socket.connect(new InetSocketAddress(trackerAddress, trackerPort));
      long connectionId = connect(socket);
      return sendAnnounce(socket, connectionId, request);
    } catch (IOException e) {
      throw new TrackerException("UDP tracker communication failed: " + e.getMessage(), e);
    }
  }

  private long connect(DatagramSocket socket) throws TrackerException, IOException {
    int transactionId = random.nextInt();

    // Build connect request
    ByteBuffer request = ByteBuffer.allocate(CONNECT_REQUEST_SIZE);
    request.putLong(PROTOCOL_ID);
    request.putInt(ACTION_CONNECT);
    request.putInt(transactionId);

    byte[] data = sendWithRetry(socket, request.array(), transactionId, CONNECT_RESPONSE_SIZE, connectTimeout);
    ByteBuffer response = ByteBuffer.wrap(data);
    int action = response.getInt();
    if (action != ACTION_CONNECT) {
      throw new TrackerException("Tracker rejected connection");
    }
    return response.getLong(8);
  }

  private AnnounceResponse sendAnnounce(DatagramSocket socket, long connectionId, AnnounceRequest request)
      throws TrackerException, IOException {
    int transactionId = random.nextInt();

    // Build announce request
    ByteBuffer buffer = ByteBuffer.allocate(ANNOUNCE_REQUEST_SIZE);
    buffer.putLong(connectionId);
    buffer.putInt(ACTION_ANNOUNCE);
    buffer.putInt(transactionId);
    buffer.put(request.infoHash());
    buffer.put(request.peerId());
    buffer.putLong(request.downloaded());
    buffer.putLong(request.left());
    buffer.putLong(request.uploaded());
    buffer.putInt(request.event().udpValue());
    buffer.putInt(0); // IP address (0 = use source IP)
    buffer.putInt(random.nextInt()); // Key (random)
    buffer.putInt(MAX_PEERS); // Bound the number of peer records requested.
    buffer.putShort((short) request.port());

    byte[] responseData = sendWithRetry(socket, buffer.array(), transactionId,
        ANNOUNCE_RESPONSE_MIN_SIZE, readTimeout);

    // Parse announce response
    return parseAnnounceResponse(responseData, socket.getInetAddress().getAddress().length);
  }

  private static void checkCancellation() throws TrackerException {
    if (Thread.currentThread().isInterrupted()) {
      throw new TrackerException("Tracker request cancelled");
    }
  }

  /** Ignore unrelated replies without extending the deadline for this attempt. */
  private byte[] sendWithRetry(DatagramSocket socket, byte[] request, int transactionId, int minimum, int timeoutMs)
      throws TrackerException, IOException {
    DatagramPacket outgoing = new DatagramPacket(request, request.length);
    // One extra byte detects datagram truncation at the response limit.
    int stride = socket.getInetAddress().getAddress().length + Short.BYTES;
    int limit = ANNOUNCE_RESPONSE_MIN_SIZE + stride * MAX_PEERS;
    byte[] data = new byte[limit + 1];
    DatagramPacket incoming = new DatagramPacket(data, data.length);
    ByteBuffer header = ByteBuffer.wrap(data);
    for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
      checkCancellation();
      socket.send(outgoing);
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs);
      while (true) {
        checkCancellation();
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
          break;
        }
        // Platform-thread DatagramSocket.receive does not wake on interrupt.
        socket.setSoTimeout((int) Math.min(200, 1 + remaining / 1_000_000));
        incoming.setLength(data.length);
        try {
          socket.receive(incoming);
        } catch (SocketTimeoutException timeout) {
          continue;
        }
        int length = incoming.getLength();
        if (length < 8 || header.getInt(4) != transactionId) {
          continue;
        }
        if (length > limit) {
          throw new TrackerException("UDP tracker response exceeds peer budget");
        }
        if (length < minimum && header.getInt(0) != ACTION_ERROR) {
          throw new TrackerException("Response too short: " + length + " < " + minimum);
        }
        return java.util.Arrays.copyOf(data, length);
      }
    }
    throw new TrackerException("Tracker request timed out after " + MAX_ATTEMPTS + " attempts");
  }

  private AnnounceResponse parseAnnounceResponse(byte[] data, int addressBytes) throws TrackerException {
    ByteBuffer buffer = ByteBuffer.wrap(data);
    int action = buffer.getInt();
    buffer.getInt(); // The receive loop checked the transaction ID.
    if (action == ACTION_ERROR) {
      // Remote error text can contain credentials or arbitrary control characters.
      return new AnnounceResponse("UDP tracker rejected the announce");
    }
    if (action != ACTION_ANNOUNCE) {
      throw new TrackerException("Invalid announce response action: " + action);
    }
    int interval = buffer.getInt();
    int leechers = buffer.getInt();
    int seeders = buffer.getInt();
    if (interval < 0 || leechers < 0 || seeders < 0) {
      throw new TrackerException("Invalid UDP tracker counts");
    }

    int stride = addressBytes + Short.BYTES;
    if (buffer.remaining() % stride != 0) {
      throw new TrackerException("Incomplete UDP tracker peer record");
    }
    List<PeerEndpoint> peers = new ArrayList<>(buffer.remaining() / stride);
    byte[] ipBytes = new byte[addressBytes];
    while (buffer.hasRemaining()) {
      buffer.get(ipBytes);
      int port = Short.toUnsignedInt(buffer.getShort());
      if (port != 0) {
        try {
          InetAddress ip = InetAddress.getByAddress(ipBytes);
          peers.add(new PeerEndpoint(new InetSocketAddress(ip, port)));
        } catch (java.net.UnknownHostException e) {
          throw new TrackerException("Invalid UDP peer address width", e);
        }
      }
    }
    return new AnnounceResponse(interval, leechers, seeders, peers);
  }
}
