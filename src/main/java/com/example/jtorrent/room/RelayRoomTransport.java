package com.example.jtorrent.room;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.net.RelaySocket;
import com.example.jtorrent.noise.NoiseChannel;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelaySession;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Rooms over a relay: a connection to the host is a relay session tagged as a room, with the encrypted handshake (Noise
 * IK, naming the host's NodeId) run over it. The relay forwards bytes it cannot read, and cannot be the host.
 */
public final class RelayRoomTransport implements RoomTransport {

  private static final Duration HANDSHAKE = Duration.ofSeconds(10);

  private final Supplier<RelayClient> client;
  private final NodeIdentity identity;
  private final Map<String, Acceptor> acceptors = new ConcurrentHashMap<>();
  private volatile boolean closed;

  /**
   * Create the transport.
   *
   * @param client gives the connection to this node's relay, or null while there is none
   * @param identity this node
   */
  public RelayRoomTransport(Supplier<RelayClient> client, NodeIdentity identity) {
    this.client = client;
    this.identity = identity;
  }

  /**
   * What the relay connection must call for connect requests, to hand rooms to this transport. Requests that are not for
   * a room that is listened for are declined.
   *
   * @return the handler
   */
  public RelayClient.Incoming incoming() {
    return new RelayClient.Incoming() {
      @Override
      public boolean accept(byte[] fromNodeId, byte[] tag) {
        return !closed && RoomTransport.isRoomTag(tag) && acceptors.containsKey(key(tag));
      }

      @Override
      public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
        Acceptor acceptor = acceptors.get(key(tag));
        if (acceptor == null || closed) {
          session.close();
          return;
        }
        Thread.ofPlatform().daemon().name("room-accept").start(() -> {
          RelaySocket socket = new RelaySocket(session, fromNodeId, null);
          try {
            socket.setSoTimeout((int) HANDSHAKE.toMillis());
            NoiseChannel.Channel channel = NoiseChannel.respond(socket.getInputStream(), socket.getOutputStream(),
                new byte[0], identity, NoiseChannel.Options.defaults());
            socket.setSoTimeout(0);
            acceptor.accepted(new NoiseLink(socket, channel));
          } catch (IOException e) {
            socket.close(); // the other node went away or is not who it says; nothing to tell anyone
          }
        });
      }
    };
  }

  @Override
  public Link dial(byte[] nodeId, byte[] roomTag, Duration timeout) throws IOException {
    RelayClient relay = client.get();
    if (relay == null || !relay.isConnected()) {
      throw new IOException("This node is not connected to a relay");
    }
    RelaySession session = relay.open(nodeId, roomTag, timeout);
    RelaySocket socket = new RelaySocket(session, nodeId, null);
    try {
      socket.setSoTimeout((int) HANDSHAKE.toMillis());
      NoiseChannel.Channel channel = NoiseChannel.initiate(socket.getInputStream(), socket.getOutputStream(), identity,
          nodeId, NoiseChannel.Options.defaults());
      socket.setSoTimeout(0);
      return new NoiseLink(socket, channel);
    } catch (IOException e) {
      socket.close();
      throw e;
    }
  }

  @Override
  public void listen(byte[] roomTag, Acceptor acceptor) {
    acceptors.put(key(roomTag), acceptor);
  }

  @Override
  public void unlisten(byte[] roomTag) {
    acceptors.remove(key(roomTag));
  }

  @Override
  public boolean isReady() {
    RelayClient relay = client.get();
    return !closed && relay != null && relay.isConnected();
  }

  @Override
  public void close() {
    closed = true;
    acceptors.clear();
  }

  private static String key(byte[] tag) {
    return java.util.HexFormat.of().formatHex(tag);
  }

  private static final class NoiseLink implements Link {
    private final RelaySocket socket;
    private final NoiseChannel.Channel channel;

    NoiseLink(RelaySocket socket, NoiseChannel.Channel channel) {
      this.socket = socket;
      this.channel = channel;
    }

    @Override
    public InputStream in() {
      return channel.in();
    }

    @Override
    public OutputStream out() {
      return channel.out();
    }

    @Override
    public byte[] peerNodeId() {
      return channel.remoteNodeId();
    }

    @Override
    public void close() {
      socket.close();
    }
  }
}
