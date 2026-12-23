package com.example.jtorrent.room;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.relay.TokenBucket;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/**
 * A room: a few people who can chat, react and (with the playback feature) watch together. One member is the host and
 * the others connect to it through the transport; the host passes messages on and keeps the list of members. Everything
 * a member says is sealed with the room key and signed by the member (see {@link RoomCodec}), so the host and the relay
 * cannot read or change it. When the host goes away the member who has been in the room longest takes over, and the
 * others find it by the same rule, with no need to agree on anything first.
 */
public final class Room implements AutoCloseable {

  /** The most bytes a chat message has. */
  public static final int MAX_CHAT_BYTES = 1000;
  /** The most bytes a reaction has (an emoji, perhaps with modifiers). */
  public static final int MAX_REACTION_BYTES = 32;
  /** The most bytes a member's name has. */
  public static final int MAX_NAME_BYTES = 40;
  /** The most bytes of a message body that other features send. */
  public static final int MAX_BODY_BYTES = 4000;
  /** The first message type that belongs to features built on rooms. */
  public static final int FIRST_EXTENSION_TYPE = 96;

  static final int MAX_FRAME = 8192;

  // the kinds of frame on a connection
  private static final byte K_HELLO = 1;
  private static final byte K_BROADCAST = 2;
  private static final byte K_TO_HOST = 3;
  private static final byte K_RELAYED = 4;
  private static final byte K_DIRECT = 5;

  // message types: below 64 the host's and the room's own, 64 and up from members, 96 and up for other features
  static final int T_HELLO = 1;
  static final int T_MEMBERS = 2;
  static final int T_ERROR = 3;
  static final int T_PING = 4;
  static final int T_PONG = 5;
  static final int T_LEAVE = 6;
  static final int T_HANDOFF = 7;
  static final int T_REMOVED = 8;
  /** Host to one member: take over the room? (8 bytes that name the offer; an offer with number 0 takes it back) */
  static final int T_OFFER = 9;
  /** The member's answer: the number, 1 or 0, and the address of the relay it opened, if the room needs one. */
  static final int T_ANSWER = 10;
  /** Host to all: whether the room is locked and who was removed, so that this outlives the host. */
  static final int T_STATE = 11;
  /** Host to all: the room is over. */
  static final int T_ENDED = 12;
  /**
   * Host to one member: the secret name the room's call has on a media server. The relay lets anybody enter a call whose
   * name they know, and whoever was removed, or has the invitation of a locked room, knows the room's id.
   */
  static final int T_CALL = 13;
  private static final int CALL_NAME_BYTES = 16;
  private static final int MAX_REMOVED = 200;
  static final int T_CHAT = 64;
  static final int T_REACT = 65;

  private static final int E_FULL = 1;
  private static final int E_SLOW_DOWN = 2;
  private static final int E_LOCKED = 3;
  private static final int E_REMOVED = 4;

  private static final byte[] END = new byte[0];

  private static final Logger LOG = Logger.getLogger("room");

  private final java.util.Set<String> removed = new java.util.LinkedHashSet<>();
  private boolean locked;
  private final NodeIdentity me;
  private final byte[] roomId;
  private final byte[] tag;
  private final byte[] roomKey;
  private final RoomCodec codec;
  private final RoomTransport transport;
  private final RoomOptions options;
  private final LongSupplier clock;
  private volatile List<URI> relays;

  private final Object lock = new Object();
  private final Object sendLock = new Object();
  private final Map<String, Entry> members = new LinkedHashMap<>();
  private final Map<String, Conn> downlinks = new LinkedHashMap<>();
  private final java.util.Set<Conn> pendingHellos = new java.util.HashSet<>();
  private final Map<String, Long> lastCounter = new java.util.HashMap<>();
  // A lost HTTP response must not turn a retry into a second room broadcast.
  private final Map<String, String> sentChats = new LinkedHashMap<>();
  private final CopyOnWriteArrayList<RoomListener> listeners = new CopyOnWriteArrayList<>();
  private final ExecutorService events = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("room-events").factory());
  private final ScheduledExecutorService timers = timers();
  private final TokenBucket sendBucket;

  private volatile String roomName;
  private volatile boolean host;
  private volatile boolean closed;
  private volatile boolean leaving;
  private byte[] hostId;
  /** Empty until somebody was removed or the room was locked: until then the call goes by the room's id. */
  private byte[] callSecret = new byte[0];
  private long epoch;
  private long nextOrder;
  private long myCounter;
  private Conn uplink;
  private byte[] announcedNext;
  private URI announcedRelay;
  /** The offer that stands: on the host the one it made, on a member the one it got. */
  private Offer offer;
  private boolean takingOver;
  private boolean sweeping;
  private boolean beating;

  private static final class Offer {
    final long number;
    final byte[] nodeId;
    boolean answered;

    Offer(long number, byte[] nodeId) {
      this.number = number;
      this.nodeId = nodeId;
    }
  }

  private static final class Entry {
    final byte[] nodeId;
    String name;
    final long order;
    boolean present;
    long awaySince;

    Entry(byte[] nodeId, String name, long order, boolean present) {
      this.nodeId = nodeId;
      this.name = name;
      this.order = order;
      this.present = present;
    }
  }

  private Room(NodeIdentity me, byte[] roomId, byte[] roomKey, String roomName, List<URI> relays,
      RoomTransport transport, RoomOptions options, LongSupplier clock) {
    this.me = me;
    this.roomId = roomId.clone();
    this.roomKey = roomKey.clone();
    this.tag = RoomTransport.tagFor(roomId);
    this.codec = new RoomCodec(roomId, roomKey);
    this.roomName = roomName;
    this.relays = List.copyOf(relays);
    this.transport = transport;
    this.options = options;
    this.clock = clock;
    this.sendBucket = new TokenBucket(options.messagesPerSecond, options.messageBurst, System::nanoTime);
  }

  private static ScheduledExecutorService timers() {
    ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
      Thread thread = new Thread(task, "room-timers");
      thread.setDaemon(true);
      return thread;
    });
    executor.setRemoveOnCancelPolicy(true);
    return executor;
  }

  // ---- making and joining -------------------------------------------------------------------------------------

  /**
   * Make a room that this node hosts.
   *
   * @param me this node
   * @param name the name this node goes by in the room
   * @param roomName the name of the room, or null
   * @param relays the relays that others reach this node through (they go into the invitation)
   * @param transport how nodes reach each other
   * @param options limits and timings
   * @return the room, with this node as its only member and the host
   */
  public static Room create(NodeIdentity me, String name, String roomName, List<URI> relays, RoomTransport transport,
      RoomOptions options) {
    return create(me, name, roomName, relays, transport, options, System::currentTimeMillis);
  }

  static Room create(NodeIdentity me, String name, String roomName, List<URI> relays, RoomTransport transport,
      RoomOptions options, LongSupplier clock) {
    byte[] id = new byte[RoomLink.ID_BYTES];
    byte[] key = new byte[RoomLink.KEY_BYTES];
    SecureRandom random = new SecureRandom();
    random.nextBytes(id);
    random.nextBytes(key);
    String cleanRoomName = roomName == null ? null : cleanText(roomName, RoomLink.MAX_NAME_BYTES, "The room name");
    Room room = new Room(me, id, key, cleanRoomName, relays, transport, options, clock);
    synchronized (room.lock) {
      room.host = true;
      room.hostId = me.nodeId();
      room.epoch = 1;
      room.members.put(room.keyOf(me.nodeId()), new Entry(me.nodeId(), cleanText(name, MAX_NAME_BYTES, "Your name"),
          ++room.nextOrder, true));
    }
    room.startHosting();
    return room;
  }

  /**
   * Join a room by its invitation.
   *
   * @param link the invitation
   * @param me this node
   * @param name the name this node goes by in the room
   * @param transport how nodes reach each other
   * @param options limits and timings
   * @return the room, once the host has said hello
   * @throws RoomException if the host cannot be reached, is not the node named in the link, or refuses
   */
  public static Room join(RoomLink link, NodeIdentity me, String name, RoomTransport transport, RoomOptions options) {
    return join(link, me, name, transport, options, System::currentTimeMillis);
  }

  static Room join(RoomLink link, NodeIdentity me, String name, RoomTransport transport, RoomOptions options,
      LongSupplier clock) {
    Room room = new Room(me, link.roomId(), link.key(), link.name(), link.relays(), transport, options, clock);
    String cleaned = cleanText(name, MAX_NAME_BYTES, "Your name");
    synchronized (room.lock) {
      room.host = false;
      room.hostId = link.hostNodeId();
      room.members.put(room.keyOf(me.nodeId()), new Entry(me.nodeId(), cleaned, 0, true));
    }
    try {
      room.connectTo(link.hostNodeId(), cleaned);
    } catch (RoomException e) {
      room.shutdown("could not join");
      throw e;
    }
    room.startMember();
    return room;
  }

  // ---- what a caller can ask ----------------------------------------------------------------------------------

  /**
   * The invitation to this room.
   *
   * @return a link naming the host that runs the room now
   */
  public RoomLink link() {
    synchronized (lock) {
      return RoomLink.of(roomId, hostId, relays, roomKey, roomName);
    }
  }

  /** @return the room's id as text */
  public String id() {
    return com.example.jtorrent.util.Base32.encode(roomId);
  }

  /** @return the room's name, or null */
  public String name() {
    return roomName;
  }

  /** @return true while this node runs the room */
  public boolean isHost() {
    return host && !closed;
  }

  /** @return true once the room has been left or has failed for good */
  public boolean isClosed() {
    return closed;
  }

  /** @return true while this node is connected to the host, or is the host and can be reached */
  public boolean isConnected() {
    if (closed) {
      return false;
    }
    if (host) {
      return transport.isReady();
    }
    synchronized (lock) {
      return uplink != null;
    }
  }

  /** @return this node's NodeId */
  public byte[] myNodeId() {
    return me.nodeId();
  }

  /** @return how many hosts the room has had, counted from 1 */
  public long epoch() {
    synchronized (lock) {
      return epoch;
    }
  }

  /** @return the members, longest-present first */
  public List<RoomMember> members() {
    synchronized (lock) {
      return snapshot();
    }
  }

  /**
   * Listen to what happens.
   *
   * @param listener the listener
   */
  public void addListener(RoomListener listener) {
    listeners.add(listener);
  }

  /**
   * Say something to everybody.
   *
   * @param text the message, 1 to {@value #MAX_CHAT_BYTES} bytes
   * @throws RoomException if it is empty or too long, if you send too fast, or if the room is not connected
   */
  public void say(String text) {
    say(text, null);
  }

  /** Remember successful local submissions only, scoped to this room's lifetime. */
  public void say(String text, String messageId) {
    String clean = cleanMessage(text, MAX_CHAT_BYTES, "A message");
    synchronized (sentChats) {
      if (messageId != null) {
        if (!messageId.matches("[a-zA-Z0-9_-]{1,64}")) {
          throw new RoomException("Invalid chat message ID");
        }
        String previous = sentChats.get(messageId);
        if (previous != null) {
          if (!previous.equals(clean)) {
            throw new RoomException("This message ID was already used for different text");
          }
          return;
        }
      }
      broadcast(T_CHAT, clean.getBytes(StandardCharsets.UTF_8));
      if (messageId != null) {
        sentChats.put(messageId, clean);
        if (sentChats.size() > 512) {
          sentChats.remove(sentChats.keySet().iterator().next());
        }
      }
      fire(new RoomEvent.Chat(self(), clean, clock.getAsLong()));
    }
  }

  /**
   * React with an emoji.
   *
   * @param emoji one emoji (at most {@value #MAX_REACTION_BYTES} bytes)
   * @throws RoomException if it is empty or too long, if you send too fast, or if the room is not connected
   */
  public void react(String emoji) {
    String clean = cleanText(emoji, MAX_REACTION_BYTES, "A reaction");
    broadcast(T_REACT, clean.getBytes(StandardCharsets.UTF_8));
    fire(new RoomEvent.Reaction(self(), clean, clock.getAsLong()));
  }

  /**
   * Send a message of a type that other features define to every other member.
   *
   * @param type {@value #FIRST_EXTENSION_TYPE} to 255
   * @param body at most {@value #MAX_BODY_BYTES} bytes
   * @throws RoomException if the room is not connected or the message is not allowed
   */
  public void sendToAll(int type, byte[] body) {
    checkExtension(type, body);
    broadcast(type, body);
  }

  /**
   * Send a message to the host alone (a host that sends to itself gets it as an event).
   *
   * @param type {@value #FIRST_EXTENSION_TYPE} to 255
   * @param body at most {@value #MAX_BODY_BYTES} bytes
   * @throws RoomException if the room is not connected or the message is not allowed
   */
  public void sendToHost(int type, byte[] body) {
    checkExtension(type, body);
    if (host) {
      fire(new RoomEvent.Message(self(), type, body.clone(), true));
      return;
    }
    Conn conn;
    synchronized (lock) {
      conn = uplink;
    }
    if (conn == null) {
      throw new RoomException("Not connected to the room right now");
    }
    emit(conn, K_TO_HOST, type, body);
  }

  /**
   * Send a message to one member (only the host can).
   *
   * @param nodeId the member
   * @param type {@value #FIRST_EXTENSION_TYPE} to 255
   * @param body at most {@value #MAX_BODY_BYTES} bytes
   * @return false if that member is not connected
   * @throws RoomException if this node is not the host or the message is not allowed
   */
  public boolean sendTo(byte[] nodeId, int type, byte[] body) {
    checkExtension(type, body);
    if (!host) {
      throw new RoomException("Only the host can send to one member");
    }
    Conn conn;
    synchronized (lock) {
      conn = downlinks.get(keyOf(nodeId));
    }
    return conn != null && emit(conn, K_DIRECT, type, body);
  }

  @Override
  public void close() {
    leave();
  }

  /** Leave the room. The host hands the room to the member who has been there longest. */
  public void leave() {
    if (closed || leaving) {
      return;
    }
    leaving = true;
    if (host && transport.relayIsHost()) {
      endForAll();
    } else if (host) {
      handOff();
    } else {
      Conn conn;
      synchronized (lock) {
        conn = uplink;
      }
      if (conn != null) {
        emit(conn, K_TO_HOST, T_LEAVE, new byte[0]);
        conn.closeAfterFlush();
        awaitFlushed(List.of(conn));
      }
    }
    shutdown("left");
  }

  // ---- hosting ------------------------------------------------------------------------------------------------

  private void startHosting() {
    transport.listen(tag, this::acceptHello);
    synchronized (lock) {
      if (!closed) {
        if (sweeping) {
          return;
        }
        sweeping = true;
        long sweep = Math.max(20, options.heartbeatMillis / 2);
        timers.scheduleWithFixedDelay(this::sweep, sweep, sweep, TimeUnit.MILLISECONDS);
        return;
      }
    }
    // Shutdown may have unregistered us before listen finished during host migration.
    transport.unlisten(tag);
  }

  private void acceptHello(RoomTransport.Link link) {
    synchronized (lock) {
      if (!closed && !leaving && host && pendingHellos.size() < options.maxMembers) {
        Conn conn = new Conn(link);
        pendingHellos.add(conn);
        var timeout = timers.schedule(() -> expireHello(conn), options.helloTimeoutMillis, TimeUnit.MILLISECONDS);
        Thread.ofPlatform().daemon().name("room-hello").start(() -> hello(conn, timeout));
        return;
      }
    }
    link.close();
  }

  private void expireHello(Conn conn) {
    synchronized (lock) {
      if (!pendingHellos.remove(conn)) {
        return;
      }
    }
    conn.close();
  }

  private void hello(Conn conn, java.util.concurrent.Future<?> timeout) {
    try {
      Frame first = conn.read();
      synchronized (lock) {
        if (!pendingHellos.remove(conn)) {
          return; // timeout or shutdown owns the connection
        }
      }
      if (first == null || first.kind != K_HELLO) {
        conn.close();
        return;
      }
      RoomCodec.Opened opened = codec.open(first.body);
      if (opened == null || opened.type() != T_HELLO || !Arrays.equals(opened.sender(), conn.link.peerNodeId())
          || opened.body().length < 2 || opened.body().length > 1 + MAX_NAME_BYTES) {
        LOG.debug("Refused a connection to the room: it is not sealed with the room key by the node that connected");
        conn.close();
        return;
      }
      String name = new String(opened.body(), 1, opened.body().length - 1, StandardCharsets.UTF_8);
      admit(conn, opened, cleanText(name, MAX_NAME_BYTES, "A name"));
    } catch (IOException | RoomException e) {
      LOG.debug("A connection to the room ended before it said hello: %s", e.getMessage());
      synchronized (lock) {
        pendingHellos.remove(conn);
      }
      conn.close();
    } finally {
      timeout.cancel(false);
    }
  }

  private void admit(Conn conn, RoomCodec.Opened hello, String name) {
    String id = keyOf(hello.sender());
    Conn replaced;
    synchronized (lock) {
      if (closed || !host || !fresh(id, hello.counter())) {
        conn.close();
        return;
      }
      Entry entry = members.get(id);
      if (removed.contains(id)) {
        conn.startWriter();
        emit(conn, K_DIRECT, T_ERROR, error(E_REMOVED, "The host removed you from this room"));
        conn.closeAfterFlush();
        return;
      }
      if (entry == null && locked) {
        conn.startWriter();
        emit(conn, K_DIRECT, T_ERROR, error(E_LOCKED, "The host has locked the room, so nobody new can come in"));
        conn.closeAfterFlush();
        return;
      }
      if (entry == null && members.size() >= options.maxMembers) {
        conn.startWriter();
        emit(conn, K_DIRECT, T_ERROR, error(E_FULL, "The room is full"));
        conn.closeAfterFlush();
        return;
      }
      boolean isNew = entry == null;
      if (isNew) {
        entry = new Entry(hello.sender(), name, ++nextOrder, true);
        members.put(id, entry);
      } else {
        entry.name = name;
        entry.present = true;
        entry.awaySince = 0;
      }
      conn.peerId = hello.sender();
      replaced = downlinks.put(id, conn);
      conn.startWriter();
      conn.lastSeen = clock.getAsLong();
      emit(conn, K_DIRECT, T_MEMBERS, membersBody());
      emit(conn, K_DIRECT, T_STATE, stateBody());
      if (callSecret.length > 0) {
        emit(conn, K_DIRECT, T_CALL, callSecret);
      }
      broadcastMembers(id);
      RoomMember member = toMember(entry);
      fire(isNew ? new RoomEvent.MemberJoined(member) : new RoomEvent.PresenceChanged(member));
    }
    if (replaced != null) {
      replaced.close();
    }
    Thread.ofPlatform().daemon().name("room-peer").start(() -> serveMember(conn, id));
  }

  private void serveMember(Conn conn, String id) {
    try {
      while (!closed) {
        Frame frame = conn.read();
        if (frame == null) {
          break;
        }
        conn.lastSeen = clock.getAsLong();
        handleFromMember(conn, id, frame);
      }
    } catch (IOException e) {
      LOG.debug("A member's connection ended: %s", e.getMessage());
    } finally {
      conn.close();
      memberLost(conn, id);
    }
  }

  private void handleFromMember(Conn conn, String id, Frame frame) throws IOException {
    if (frame.kind != K_BROADCAST && frame.kind != K_TO_HOST) {
      throw new IOException("A member sent a frame only the host may send");
    }
    RoomCodec.Opened opened = codec.open(frame.body);
    if (opened == null || !Arrays.equals(opened.sender(), conn.peerId)) {
      throw new IOException("A member sent a message that is not its own");
    }
    synchronized (lock) {
      if (!fresh(id, opened.counter())) {
        return; // a copy of something that has been seen
      }
    }
    int type = opened.type();
    if (frame.kind == K_TO_HOST) {
      switch (type) {
        case T_PING -> emit(conn, K_DIRECT, T_PONG, new byte[0]);
        case T_LEAVE -> {
          conn.close();
          removeMember(id, "left");
        }
        case T_ANSWER -> answered(conn, opened.body());
        default -> {
          if (type >= FIRST_EXTENSION_TYPE && opened.body().length <= MAX_BODY_BYTES) {
            fire(new RoomEvent.Message(memberOf(opened.sender()), type, opened.body(), true));
          }
        }
      }
      return;
    }
    if (type < T_CHAT || !allowedBody(type, opened.body())) {
      return;
    }
    if (type < FIRST_EXTENSION_TYPE && conn.bucket.take(1) > 0) {
      emit(conn, K_DIRECT, T_ERROR, error(E_SLOW_DOWN, "You are sending too fast; wait a moment"));
      return;
    }
    synchronized (lock) {
      for (Map.Entry<String, Conn> other : downlinks.entrySet()) {
        if (!other.getKey().equals(id)) {
          other.getValue().send(K_RELAYED, frame.body);
        }
      }
    }
    deliver(opened);
  }

  private void memberLost(Conn conn, String id) {
    synchronized (lock) {
      if (downlinks.get(id) != conn) {
        return; // it came back on another connection already, or left
      }
      downlinks.remove(id);
      if (offer != null && Arrays.equals(offer.nodeId, conn.peerId)) {
        dropOffer("failed", "They lost their connection");
      }
      Entry entry = members.get(id);
      if (entry == null || closed) {
        return;
      }
      entry.present = false;
      entry.awaySince = clock.getAsLong();
      broadcastMembers(null);
      fire(new RoomEvent.PresenceChanged(toMember(entry)));
    }
  }

  /**
   * Remove a member (host only). The member is told and leaves; it cannot come back to this room, whoever hosts it.
   *
   * @param nodeId the member's node id
   */
  public void remove(byte[] nodeId) {
    String id = keyOf(nodeId);
    Conn conn;
    synchronized (lock) {
      if (closed || !host) {
        throw new RoomException("Only the host can remove someone");
      }
      if (Arrays.equals(nodeId, me.nodeId())) {
        throw new RoomException("You cannot remove yourself; leave the room instead");
      }
      if (!members.containsKey(id)) {
        throw new RoomException("That person is not in this room");
      }
      removed.add(id);
      emitAll(new ArrayList<>(downlinks.values()), K_DIRECT, T_STATE, stateBody());
      conn = downlinks.get(id);
      if (conn != null) {
        emit(conn, K_DIRECT, T_REMOVED, new byte[0]);
        conn.closeAfterFlush();
      }
      moveCall();
    }
    if (conn != null) {
      awaitFlushed(List.of(conn));
    }
    removeMember(id, "removed by the host");
  }

  /**
   * Lock the room (host only): nobody new can come in, members who were in can still come back.
   *
   * @param on true to lock, false to open again
   */
  public void setLocked(boolean on) {
    synchronized (lock) {
      if (closed || !host) {
        throw new RoomException("Only the host can lock the room");
      }
      if (locked == on) {
        return;
      }
      locked = on;
      emitAll(new ArrayList<>(downlinks.values()), K_DIRECT, T_STATE, stateBody());
      fire(new RoomEvent.LockChanged(on));
      if (on) {
        moveCall();
      }
    }
  }

  /** Give the call a name that only those who may be in it now get to know. Called under the lock, by the host. */
  private void moveCall() {
    byte[] next = new byte[CALL_NAME_BYTES];
    new SecureRandom().nextBytes(next);
    callSecret = next;
    List<Conn> staying = new ArrayList<>();
    downlinks.forEach((id, conn) -> {
      if (!removed.contains(id)) {
        staying.add(conn);
      }
    });
    emitAll(staying, K_DIRECT, T_CALL, next);
    fire(new RoomEvent.CallMoved());
  }

  /**
   * The name the room's call has on a media server.
   *
   * @return the room's id, or a secret name once somebody was removed or the room was locked
   */
  public String callName() {
    synchronized (lock) {
      return callSecret.length == 0 ? id() : HexFormat.of().formatHex(callSecret);
    }
  }

  /**
   * Whether the room is locked.
   *
   * @return true when nobody new can come in
   */
  public boolean isLocked() {
    synchronized (lock) {
      return locked;
    }
  }

  private void removeMember(String id, String reason) {
    synchronized (lock) {
      Entry entry = members.remove(id);
      Conn conn = downlinks.remove(id);
      if (conn != null) {
        conn.close();
      }
      if (entry == null) {
        return;
      }
      lastCounter.remove(id);
      broadcastMembers(null);
      fire(new RoomEvent.MemberLeft(toMemberAway(entry), reason));
    }
  }

  private void sweep() {
    if (closed || !host) {
      return;
    }
    long now = clock.getAsLong();
    List<String> forgotten = new ArrayList<>();
    List<Conn> silent = new ArrayList<>();
    synchronized (lock) {
      for (Map.Entry<String, Entry> entry : members.entrySet()) {
        Entry member = entry.getValue();
        if (Arrays.equals(member.nodeId, me.nodeId())) {
          continue;
        }
        Conn conn = downlinks.get(entry.getKey());
        if (member.present && conn != null && now - conn.lastSeen > 3 * options.heartbeatMillis) {
          silent.add(conn);
        }
        if (!member.present && now - member.awaySince > options.awayGraceMillis) {
          forgotten.add(entry.getKey());
        }
      }
    }
    silent.forEach(Conn::close);
    forgotten.forEach(id -> removeMember(id, "away for too long"));
  }

  // ---- handing the room over ----------------------------------------------------------------------------------

  /**
   * Ask a member to take over the room (host only). Nothing changes until that person agrees; an earlier offer that was
   * not answered is taken back.
   *
   * @param nodeId the member's node id
   */
  public void offerHost(byte[] nodeId) {
    synchronized (lock) {
      if (closed || leaving || !host) {
        throw new RoomException("Only the host can hand over the room");
      }
      if (Arrays.equals(nodeId, me.nodeId())) {
        throw new RoomException("You are the host already");
      }
      Conn conn = downlinks.get(keyOf(nodeId));
      if (conn == null) {
        throw new RoomException("That person is not connected");
      }
      if (offer != null && offer.answered) {
        throw new RoomException("The room is being handed over already");
      }
      dropOffer("cancelled", null);
      Offer made = new Offer(new SecureRandom().nextLong(1, Long.MAX_VALUE), nodeId.clone());
      offer = made;
      emit(conn, K_DIRECT, T_OFFER, ByteBuffer.allocate(8).putLong(made.number).array());
      timers.schedule(() -> expireOffer(made), options.offerMillis, TimeUnit.MILLISECONDS);
    }
  }

  /** Take back an offer that was not answered yet (host only); does nothing when there is none. */
  public void cancelOffer() {
    synchronized (lock) {
      if (host && offer != null && !offer.answered) {
        dropOffer("cancelled", null);
      }
    }
  }

  /** @return on the host who was asked to take over, on a member itself when it was asked; null when nobody was */
  public byte[] offeredTo() {
    synchronized (lock) {
      return offer == null ? null : offer.nodeId.clone();
    }
  }

  /**
   * Answer the host's offer.
   *
   * @param accept true to become the host
   */
  public void answerOffer(boolean accept) {
    Offer got;
    Conn conn;
    synchronized (lock) {
      got = offer;
      conn = uplink;
      if (closed || host || got == null || got.answered || conn == null) {
        throw new RoomException("There is no offer to answer any more");
      }
      got.answered = true;
      takingOver = accept;
      if (!accept) {
        offer = null;
      }
    }
    if (!accept) {
      emit(conn, K_TO_HOST, T_ANSWER, answer(got.number, false, null));
      return;
    }
    URI relay;
    try {
      relay = transport.prepareToHost();
    } catch (IOException e) {
      synchronized (lock) {
        offer = null;
        takingOver = false;
      }
      emit(conn, K_TO_HOST, T_ANSWER, answer(got.number, false, null));
      throw new RoomException("This computer cannot host the party: " + e.getMessage(), e);
    }
    if (!emit(conn, K_TO_HOST, T_ANSWER, answer(got.number, true, relay))) {
      synchronized (lock) {
        offer = null;
        takingOver = false;
      }
      transport.abandonHosting();
      throw new RoomException("The connection to the host was lost, so the room was not handed over");
    }
    timers.schedule(() -> expireOffer(got), options.offerMillis, TimeUnit.MILLISECONDS);
  }

  private static byte[] answer(long number, boolean accept, URI relay) {
    byte[] address = relay == null ? new byte[0] : relay.toString().getBytes(StandardCharsets.UTF_8);
    return ByteBuffer.allocate(9 + address.length).putLong(number).put((byte) (accept ? 1 : 0)).put(address).array();
  }

  private void expireOffer(Offer old) {
    boolean mine;
    synchronized (lock) {
      if (offer != old || closed || host && old.answered) {
        return;
      }
      mine = !host;
      takingOver = false;
      dropOffer("expired", null);
    }
    if (mine) {
      transport.abandonHosting();
    }
  }

  /** Forget the offer that stands and say why; the host also tells the member. Call under the lock. */
  private void dropOffer(String state, String text) {
    if (offer == null) {
      return;
    }
    Offer old = offer;
    offer = null;
    Conn conn = host ? downlinks.get(keyOf(old.nodeId)) : null;
    if (conn != null) {
      emit(conn, K_DIRECT, T_OFFER, new byte[8]);
    }
    Entry entry = members.get(keyOf(old.nodeId));
    fire(new RoomEvent.HostOffer(state, entry == null ? memberOf(old.nodeId) : toMember(entry), text));
  }

  /** The member said yes or no. */
  private void answered(Conn conn, byte[] body) {
    if (body.length < 9) {
      return;
    }
    ByteBuffer in = ByteBuffer.wrap(body);
    long number = in.getLong();
    boolean yes = in.get() == 1;
    byte[] rest = new byte[in.remaining()];
    in.get(rest);
    Offer made;
    synchronized (lock) {
      made = offer;
      if (closed || leaving || !host || made == null || made.answered || made.number != number
          || !Arrays.equals(made.nodeId, conn.peerId)) {
        return; // an answer to an offer that does not stand
      }
      if (!yes) {
        offer = null;
        fire(new RoomEvent.HostOffer("declined", memberOf(made.nodeId), null));
        return;
      }
      made.answered = true;
    }
    // the relay of the next host is tried first, and this thread reads what that member sends
    Thread.ofPlatform().daemon().name("room-handover").start(() -> transfer(made, rest));
  }

  private void transfer(Offer made, byte[] address) {
    URI relay = null;
    if (transport.relayIsHost()) {
      try {
        relay = checkedRelay(address);
        transport.probe(relay);
      } catch (IOException | RuntimeException e) {
        LOG.debug("The next host cannot be reached: %s", e.getMessage());
        synchronized (lock) {
          if (offer == made) {
            dropOffer("failed", "Their computer cannot be reached from here; its firewall may block PeerNexus");
          }
        }
        return;
      }
    }
    List<Conn> all;
    synchronized (lock) {
      if (closed || leaving || !host || offer != made || !downlinks.containsKey(keyOf(made.nodeId))) {
        return;
      }
      fire(new RoomEvent.HostOffer("accepted", memberOf(made.nodeId), null));
      offer = null;
      host = false; // from here on there is no host until the next one starts: never two
      all = new ArrayList<>(downlinks.values());
      downlinks.clear();
      emitAll(all, K_DIRECT, T_HANDOFF, handOffBody(made.nodeId, relay));
    }
    transport.unlisten(tag);
    all.forEach(Conn::closeAfterFlush);
    awaitFlushed(all);
    startMember();
    fire(new RoomEvent.Reconnecting());
    recover(me.nodeId(), made.nodeId, relay);
  }

  /**
   * This node hosts the room on its own computer, which has another address now: invitations made from here on carry it.
   *
   * @param relay the new address
   */
  void movedTo(URI relay) {
    synchronized (lock) {
      if (closed) {
        return;
      }
      relays = List.of(relay);
    }
    fire(new RoomEvent.Notice("This computer has a new network address. The old invite no longer works: send the new one"));
  }

  /** The address of a relay on a member's computer: plain http to a private or loopback address, nothing else. */
  private static URI checkedRelay(byte[] address) throws IOException {
    URI uri = URI.create(new String(address, StandardCharsets.UTF_8));
    String name = uri.getHost();
    if (!"http".equals(uri.getScheme()) || name == null || !name.matches("[0-9.]+") || uri.getPort() < 1
        || uri.getUserInfo() != null || uri.getQuery() != null) {
      throw new IOException("That is not the address of a computer on this network");
    }
    java.net.InetAddress ip = java.net.InetAddress.getByName(name);
    if (!ip.isSiteLocalAddress() && !ip.isLoopbackAddress()) {
      throw new IOException("That is not a private address");
    }
    return uri;
  }

  private byte[] handOffBody(byte[] next, URI relay) {
    byte[] address = relay == null ? new byte[0] : relay.toString().getBytes(StandardCharsets.UTF_8);
    return ByteBuffer.allocate(32 + 8 + address.length).put(next).putLong(epoch + 1).put(address).array();
  }

  private byte[] stateBody() {
    List<String> ids = new ArrayList<>(removed);
    ids = ids.subList(Math.max(0, ids.size() - MAX_REMOVED), ids.size());
    ByteBuffer out = ByteBuffer.allocate(3 + 32 * ids.size()).put((byte) (locked ? 1 : 0)).putShort((short) ids.size());
    ids.forEach(id -> out.put(HexFormat.of().parseHex(id)));
    return out.array();
  }

  private void applyState(byte[] body) throws IOException {
    if (body.length < 3 || body.length != 3 + 32 * (ByteBuffer.wrap(body).getShort(1) & 0xffff)) {
      throw new IOException("The state of the room is cut short");
    }
    synchronized (lock) {
      boolean now = body[0] == 1;
      boolean changed = now != locked;
      locked = now;
      removed.clear();
      for (int at = 3; at < body.length; at += 32) {
        removed.add(keyOf(Arrays.copyOfRange(body, at, at + 32)));
      }
      if (changed) {
        fire(new RoomEvent.LockChanged(now));
      }
    }
  }

  /** The room lives on this computer: nobody can carry on without it, so everyone is told that it is over. */
  private void endForAll() {
    List<Conn> all;
    synchronized (lock) {
      all = new ArrayList<>(downlinks.values());
      emitAll(all, K_DIRECT, T_ENDED, new byte[0]);
    }
    all.forEach(Conn::closeAfterFlush);
    awaitFlushed(all);
  }

  private void handOff() {
    List<Conn> all;
    synchronized (lock) {
      Entry next = null;
      for (Entry entry : members.values()) {
        if (entry.present && !Arrays.equals(entry.nodeId, me.nodeId()) && downlinks.containsKey(keyOf(entry.nodeId))
            && (next == null || entry.order < next.order)) {
          next = entry;
        }
      }
      all = new ArrayList<>(downlinks.values());
      if (next != null) {
        emitAll(all, K_DIRECT, T_HANDOFF, handOffBody(next.nodeId, null));
      }
    }
    all.forEach(Conn::closeAfterFlush);
    awaitFlushed(all);
  }

  private void awaitFlushed(List<Conn> all) {
    long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
    for (Conn conn : all) {
      while (!conn.flushed && System.nanoTime() < deadline) {
        pause(5);
      }
    }
  }

  // ---- being a member -----------------------------------------------------------------------------------------

  private void startMember() {
    synchronized (lock) {
      if (beating || closed) {
        return;
      }
      beating = true;
    }
    long beat = options.heartbeatMillis;
    timers.scheduleWithFixedDelay(this::heartbeat, beat, beat, TimeUnit.MILLISECONDS);
  }

  private void heartbeat() {
    if (closed || host) {
      return;
    }
    Conn conn;
    synchronized (lock) {
      conn = uplink;
    }
    if (conn == null) {
      return;
    }
    if (clock.getAsLong() - conn.lastSeen > 3 * options.heartbeatMillis) {
      conn.close(); // the host has said nothing for three beats; the reader sees it and recovers
      return;
    }
    emit(conn, K_TO_HOST, T_PING, new byte[0]);
  }

  /** Connect to a host, say hello and wait for its list of members. Throws if that does not work. */
  private void connectTo(byte[] hostNode, String myName) {
    RoomTransport.Link link;
    try {
      link = transport.dial(hostNode, tag, Duration.ofMillis(options.dialTimeoutMillis));
    } catch (IOException e) {
      throw new RoomException("Nobody is hosting this room right now. The invite may be old: ask the host for a new one ("
          + e.getMessage() + ")", e);
    }
    Conn conn = new Conn(link);
    conn.peerId = hostNode;
    conn.startWriter();
    CompletableFuture<Void> welcomed = new CompletableFuture<>();
    conn.welcomed = welcomed;
    conn.lastSeen = clock.getAsLong();
    byte[] nameBytes = myName.getBytes(StandardCharsets.UTF_8);
    emit(conn, K_HELLO, T_HELLO, ByteBuffer.allocate(1 + nameBytes.length).put((byte) 1).put(nameBytes).array());
    Thread.ofPlatform().daemon().name("room-uplink").start(() -> serveHost(conn, hostNode));
    try {
      welcomed.get(options.helloTimeoutMillis, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      conn.close();
      throw new RoomException("Interrupted while joining");
    } catch (TimeoutException e) {
      conn.close();
      throw new RoomException("The host did not answer");
    } catch (ExecutionException e) {
      conn.close();
      throw e.getCause() instanceof RoomException refused ? refused : new RoomException("Could not join", e.getCause());
    }
    synchronized (lock) {
      if (conn.closing) {
        throw new RoomException("The host closed the connection");
      }
      Conn old = uplink;
      uplink = conn;
      if (old != null && old != conn) {
        old.close();
      }
    }
  }

  private void serveHost(Conn conn, byte[] hostNode) {
    try {
      while (!closed) {
        Frame frame = conn.read();
        if (frame == null) {
          break;
        }
        conn.lastSeen = clock.getAsLong();
        handleFromHost(conn, hostNode, frame);
      }
    } catch (IOException e) {
      LOG.debug("The connection to the host ended: %s", e.getMessage());
    } finally {
      conn.close();
      if (conn.welcomed != null && !conn.welcomed.isDone()) {
        conn.welcomed.completeExceptionally(new RoomException("The host closed the connection"));
      }
      hostLost(conn);
    }
  }

  private void handleFromHost(Conn conn, byte[] hostNode, Frame frame) throws IOException {
    if (frame.kind != K_RELAYED && frame.kind != K_DIRECT) {
      throw new IOException("The host sent a frame only a member may send");
    }
    RoomCodec.Opened opened = codec.open(frame.body);
    if (opened == null) {
      throw new IOException("The host sent a message that is not sealed with the room key");
    }
    synchronized (lock) {
      if (!fresh(keyOf(opened.sender()), opened.counter())) {
        return;
      }
    }
    if (frame.kind == K_RELAYED) {
      if (opened.type() >= T_CHAT && allowedBody(opened.type(), opened.body())) {
        deliver(opened);
      }
      return;
    }
    if (!Arrays.equals(opened.sender(), hostNode)) {
      throw new IOException("A message that only the host may send came from another node");
    }
    switch (opened.type()) {
      case T_MEMBERS -> {
        applyMembers(opened.body());
        if (conn.welcomed != null) {
          conn.welcomed.complete(null);
        }
      }
      case T_ERROR -> {
        String text = new String(opened.body(), 1, opened.body().length - 1, StandardCharsets.UTF_8);
        if (conn.welcomed != null && !conn.welcomed.isDone()) {
          conn.welcomed.completeExceptionally(new RoomException(text));
        } else {
          fire(new RoomEvent.Notice(text));
        }
      }
      case T_REMOVED -> {
        synchronized (lock) {
          leaving = true; // the connection ending next is no reason to look for another host
        }
        Thread.ofPlatform().daemon().name("room-removed").start(() -> shutdown("The host removed you from the room"));
      }
      case T_ENDED -> {
        synchronized (lock) {
          leaving = true;
        }
        Thread.ofPlatform().daemon().name("room-ended").start(() -> shutdown("The host ended the party"));
      }
      case T_STATE -> applyState(opened.body());
      case T_CALL -> {
        if (opened.body().length != CALL_NAME_BYTES) {
          throw new IOException("The name of the call is cut short");
        }
        synchronized (lock) {
          if (!Arrays.equals(callSecret, opened.body())) {
            callSecret = opened.body();
            fire(new RoomEvent.CallMoved());
          }
        }
      }
      case T_OFFER -> offered(opened.body());
      case T_HANDOFF -> {
        if (opened.body().length < 40) {
          throw new IOException("The handover is cut short");
        }
        byte[] next = Arrays.copyOf(opened.body(), 32);
        byte[] address = Arrays.copyOfRange(opened.body(), 40, opened.body().length);
        URI relay = null;
        try {
          relay = address.length == 0 ? null : checkedRelay(address);
        } catch (IllegalArgumentException e) {
          throw new IOException("The handover names no usable relay", e);
        }
        synchronized (lock) {
          announcedNext = next;
          announcedRelay = relay;
        }
      }
      case T_PONG -> LOG.debug("The host answered a heartbeat");
      default -> {
        if (opened.type() >= FIRST_EXTENSION_TYPE && opened.body().length <= MAX_BODY_BYTES) {
          fire(new RoomEvent.Message(memberOf(opened.sender()), opened.type(), opened.body(), true));
        }
      }
    }
  }

  /** The host asks this node to take over, or takes that back. */
  private void offered(byte[] body) {
    if (body.length != 8) {
      return;
    }
    long number = ByteBuffer.wrap(body).getLong();
    boolean abandoned;
    synchronized (lock) {
      abandoned = takingOver;
      takingOver = false;
      if (number == 0) {
        dropOffer("cancelled", null);
      } else {
        offer = new Offer(number, me.nodeId());
        Offer got = offer;
        fire(new RoomEvent.HostOffer("offered", memberOf(me.nodeId()), null));
        timers.schedule(() -> {
          synchronized (lock) {
            if (offer == got && !got.answered) {
              dropOffer("expired", null);
            }
          }
        }, options.offerMillis, TimeUnit.MILLISECONDS);
      }
    }
    if (abandoned) {
      transport.abandonHosting();
    }
  }

  private void hostLost(Conn conn) {
    byte[] lostHost;
    byte[] next;
    URI relay;
    boolean abandoned;
    synchronized (lock) {
      if (closed || leaving || host || uplink != conn) {
        return;
      }
      uplink = null;
      lostHost = hostId;
      next = announcedNext;
      relay = announcedRelay;
      announcedNext = null; // an announcement is good for one change of hosts
      announcedRelay = null;
      boolean mine = next != null && Arrays.equals(next, me.nodeId());
      abandoned = takingOver && !mine;
      if (!mine) {
        takingOver = false;
        dropOffer("cancelled", null);
      }
      offer = null;
    }
    if (abandoned) {
      transport.abandonHosting();
    }
    fire(new RoomEvent.Reconnecting());
    Thread.ofPlatform().daemon().name("room-recover").start(() -> recover(lostHost, next, relay));
  }

  private void recover(byte[] lostHost, byte[] announced, URI relay) {
    if (relay != null) {
      relays = List.of(relay);
      transport.moveTo(relay);
    }
    String myName;
    List<byte[]> candidates = new ArrayList<>();
    synchronized (lock) {
      myName = members.get(keyOf(me.nodeId())).name;
      List<Entry> ordered = new ArrayList<>(members.values());
      ordered.sort((a, b) -> Long.compare(a.order, b.order));
      if (announced != null) {
        candidates.add(announced);
      }
      for (Entry entry : ordered) {
        if (entry.present && !Arrays.equals(entry.nodeId, lostHost)
            && candidates.stream().noneMatch(c -> Arrays.equals(c, entry.nodeId))) {
          candidates.add(entry.nodeId);
        }
      }
      if (candidates.stream().noneMatch(c -> Arrays.equals(c, me.nodeId()))) {
        candidates.add(me.nodeId());
      }
    }
    if (transport.relayIsHost()) {
      // everyone is reached through the host's computer, so only the one it names (or it, once it is back) can go on
      byte[] only = announced == null ? lostHost : announced;
      if (Arrays.equals(only, me.nodeId())) {
        promote(lostHost);
      } else if (!retry(only, myName)) {
        endWithoutHost();
      }
      return;
    }
    // first the host that was there: a blip in the network is not a reason to change hosts
    if (announced == null && retry(lostHost, myName)) {
      return;
    }
    while (!closed && !leaving) {
      for (byte[] candidate : candidates) {
        if (closed || leaving) {
          return;
        }
        if (Arrays.equals(candidate, me.nodeId())) {
          promote(lostHost);
          return;
        }
        if (retry(candidate, myName)) {
          return;
        }
      }
    }
  }

  /** Try to reach a node for the retry time, not counting the time this node had no relay. */
  private boolean retry(byte[] node, String myName) {
    boolean bound = transport.relayIsHost();
    long deadline = System.nanoTime() + (bound ? options.lostHostMillis : options.hostRetryMillis) * 1_000_000L;
    while (!closed && !leaving) {
      if (!transport.isReady() && !(bound && System.nanoTime() > deadline)) {
        if (!bound) {
          deadline += 50_000_000L; // offline here: the other node is not to blame
        }
        pause(50);
        continue;
      }
      if (System.nanoTime() > deadline) {
        return false;
      }
      try {
        connectTo(node, myName);
        fire(new RoomEvent.Reconnected());
        return true;
      } catch (RoomException e) {
        LOG.debug("Could not reach a candidate for the host yet: %s", e.getMessage());
        pause(options.retryPauseMillis);
      }
    }
    return false;
  }

  private void endWithoutHost() {
    synchronized (lock) {
      if (closed || leaving) {
        return;
      }
      leaving = true;
    }
    shutdown("The host's computer can no longer be reached, so the party ended. Ask for a new invite");
  }

  private void promote(byte[] lostHost) {
    synchronized (lock) {
      if (closed || host) {
        return;
      }
      boolean stays = takingOver || Arrays.equals(lostHost, me.nodeId()); // the last host asked for this and is still here
      takingOver = false;
      offer = null;
      for (Entry entry : members.values()) {
        nextOrder = Math.max(nextOrder, entry.order);
      }
      host = true;
      epoch++;
      hostId = me.nodeId();
      announcedNext = null;
      long now = clock.getAsLong();
      String lostKey = keyOf(lostHost);
      Entry gone = null;
      if (!stays) {
        gone = members.remove(lostKey);
        lastCounter.remove(lostKey);
      }
      for (Entry entry : members.values()) {
        if (!Arrays.equals(entry.nodeId, me.nodeId())) {
          entry.present = false;
          entry.awaySince = now;
        }
      }
      if (gone != null) {
        fire(new RoomEvent.MemberLeft(toMemberAway(gone), "the host went away"));
      }
      Conn old = uplink;
      uplink = null;
      if (old != null) {
        old.close();
      }
      fire(new RoomEvent.HostChanged(toMember(members.get(keyOf(me.nodeId()))), epoch));
    }
    startHosting();
    fire(new RoomEvent.Reconnected());
  }

  // ---- shared -------------------------------------------------------------------------------------------------

  private void broadcast(int type, byte[] body) {
    if (closed || leaving) {
      throw new RoomException("The room has been left");
    }
    // only chat and reactions count against the limit; a call's signalling must not use up what chat may send
    if (type < FIRST_EXTENSION_TYPE && sendBucket.take(1) > 0) {
      throw new RoomException("You are sending too fast; wait a moment");
    }
    if (host) {
      List<Conn> all;
      synchronized (lock) {
        all = new ArrayList<>(downlinks.values());
      }
      emitAll(all, K_RELAYED, type, body);
      return;
    }
    Conn conn;
    synchronized (lock) {
      conn = uplink;
    }
    if (conn == null) {
      throw new RoomException("Not connected to the room right now");
    }
    if (!emit(conn, K_BROADCAST, type, body) && type == T_CHAT) {
      throw new RoomException("The connection closed before sending. Reconnect and retry.");
    }
  }

  /** Seal a message with the next counter and queue it; the counter and the queue order agree. */
  private boolean emit(Conn conn, byte kind, int type, byte[] body) {
    synchronized (sendLock) {
      myCounter = Math.max(myCounter + 1, clock.getAsLong());
      return conn.send(kind, codec.seal(me, myCounter, type, body));
    }
  }

  private void emitAll(Collection<Conn> conns, byte kind, int type, byte[] body) {
    synchronized (sendLock) {
      myCounter = Math.max(myCounter + 1, clock.getAsLong());
      byte[] envelope = codec.seal(me, myCounter, type, body);
      for (Conn conn : conns) {
        conn.send(kind, envelope);
      }
    }
  }

  private void deliver(RoomCodec.Opened message) {
    RoomMember from = memberOf(message.sender());
    long at = clock.getAsLong();
    switch (message.type()) {
      case T_CHAT -> fire(new RoomEvent.Chat(from, new String(message.body(), StandardCharsets.UTF_8), at));
      case T_REACT -> fire(new RoomEvent.Reaction(from, new String(message.body(), StandardCharsets.UTF_8), at));
      default -> {
        if (message.type() >= FIRST_EXTENSION_TYPE) {
          fire(new RoomEvent.Message(from, message.type(), message.body(), false));
        }
      }
    }
  }

  private static boolean allowedBody(int type, byte[] body) {
    return switch (type) {
      case T_CHAT -> body.length > 0 && body.length <= MAX_CHAT_BYTES && validText(body);
      case T_REACT -> body.length > 0 && body.length <= MAX_REACTION_BYTES && validText(body);
      default -> type >= FIRST_EXTENSION_TYPE && body.length <= MAX_BODY_BYTES;
    };
  }

  private static boolean validText(byte[] body) {
    try {
      StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body));
      return true;
    } catch (CharacterCodingException e) {
      return false;
    }
  }

  private void checkExtension(int type, byte[] body) {
    if (type < FIRST_EXTENSION_TYPE || type > 255) {
      throw new RoomException("Message types from " + FIRST_EXTENSION_TYPE + " to 255 are for features");
    }
    if (body.length > MAX_BODY_BYTES) {
      throw new RoomException("The message is too long (more than " + MAX_BODY_BYTES + " bytes)");
    }
    if (closed || leaving) {
      throw new RoomException("The room has been left");
    }
  }

  /** Whether a counter is newer than every one seen from that sender; remembers it. Call under the lock. */
  private boolean fresh(String sender, long counter) {
    Long last = lastCounter.get(sender);
    if (last != null && counter <= last) {
      return false;
    }
    lastCounter.put(sender, counter);
    return true;
  }

  private void broadcastMembers(String except) {
    List<Conn> others = new ArrayList<>();
    for (Map.Entry<String, Conn> entry : downlinks.entrySet()) {
      if (!entry.getKey().equals(except)) {
        others.add(entry.getValue());
      }
    }
    emitAll(others, K_DIRECT, T_MEMBERS, membersBody());
  }

  private byte[] membersBody() {
    byte[] name = roomName == null ? new byte[0] : roomName.getBytes(StandardCharsets.UTF_8);
    List<Entry> all = new ArrayList<>(members.values());
    int size = 8 + 32 + 1 + name.length + 2;
    for (Entry entry : all) {
      size += 32 + 8 + 1 + 1 + entry.name.getBytes(StandardCharsets.UTF_8).length;
    }
    ByteBuffer out = ByteBuffer.allocate(size);
    out.putLong(epoch).put(hostId).put((byte) name.length).put(name).putShort((short) all.size());
    for (Entry entry : all) {
      byte[] n = entry.name.getBytes(StandardCharsets.UTF_8);
      out.put(entry.nodeId).putLong(entry.order).put((byte) (entry.present ? 1 : 0)).put((byte) n.length).put(n);
    }
    return out.array();
  }

  private void applyMembers(byte[] body) throws IOException {
    List<RoomEvent> changes = new ArrayList<>();
    try {
      ByteBuffer in = ByteBuffer.wrap(body);
      long newEpoch = in.getLong();
      byte[] newHost = new byte[32];
      in.get(newHost);
      int nameLength = in.get() & 0xff;
      byte[] name = new byte[nameLength];
      in.get(name);
      int count = in.getShort() & 0xffff;
      if (count > 1024) {
        throw new IOException("The list of members is too long");
      }
      Map<String, Entry> incoming = new LinkedHashMap<>();
      for (int i = 0; i < count; i++) {
        byte[] id = new byte[32];
        in.get(id);
        long order = in.getLong();
        boolean present = in.get() != 0;
        byte[] n = new byte[in.get() & 0xff];
        in.get(n);
        incoming.put(keyOf(id), new Entry(id, new String(n, StandardCharsets.UTF_8), order, present));
      }
      synchronized (lock) {
        if (newEpoch < epoch) {
          return; // a list from a host that has been replaced
        }
        boolean hostChanged = !Arrays.equals(newHost, hostId);
        epoch = newEpoch;
        hostId = newHost;
        if (nameLength > 0) {
          roomName = new String(name, StandardCharsets.UTF_8);
        }
        for (Map.Entry<String, Entry> old : new ArrayList<>(members.entrySet())) {
          if (!incoming.containsKey(old.getKey())) {
            members.remove(old.getKey());
            lastCounter.remove(old.getKey());
            if (!Arrays.equals(old.getValue().nodeId, me.nodeId())) {
              changes.add(new RoomEvent.MemberLeft(toMemberAway(old.getValue()), "left"));
            }
          }
        }
        for (Map.Entry<String, Entry> now : incoming.entrySet()) {
          Entry before = members.get(now.getKey());
          members.put(now.getKey(), now.getValue());
          if (before == null) {
            changes.add(new RoomEvent.MemberJoined(toMember(now.getValue())));
          } else if (before.present != now.getValue().present) {
            changes.add(new RoomEvent.PresenceChanged(toMember(now.getValue())));
          }
        }
        if (hostChanged && members.containsKey(keyOf(newHost))) {
          changes.add(new RoomEvent.HostChanged(toMember(members.get(keyOf(newHost))), newEpoch));
        }
      }
    } catch (java.nio.BufferUnderflowException e) {
      throw new IOException("The list of members is cut short");
    }
    changes.forEach(this::fire);
  }

  private List<RoomMember> snapshot() {
    List<Entry> ordered = new ArrayList<>(members.values());
    ordered.sort((a, b) -> Long.compare(a.order, b.order));
    List<RoomMember> out = new ArrayList<>();
    for (Entry entry : ordered) {
      out.add(toMember(entry));
    }
    return out;
  }

  private RoomMember toMember(Entry entry) {
    return new RoomMember(entry.nodeId.clone(), entry.name, entry.order, entry.present,
        Arrays.equals(entry.nodeId, hostId));
  }

  private RoomMember toMemberAway(Entry entry) {
    return new RoomMember(entry.nodeId.clone(), entry.name, entry.order, false, false);
  }

  private RoomMember self() {
    synchronized (lock) {
      return toMember(members.get(keyOf(me.nodeId())));
    }
  }

  private RoomMember memberOf(byte[] nodeId) {
    synchronized (lock) {
      Entry entry = members.get(keyOf(nodeId));
      return entry == null ? new RoomMember(nodeId.clone(), "?", 0, true, false) : toMember(entry);
    }
  }

  private String keyOf(byte[] nodeId) {
    return HexFormat.of().formatHex(nodeId);
  }

  private static byte[] error(int code, String text) {
    byte[] message = text.getBytes(StandardCharsets.UTF_8);
    return ByteBuffer.allocate(1 + message.length).put((byte) code).put(message).array();
  }

  private void fire(RoomEvent event) {
    try {
      events.execute(() -> {
        for (RoomListener listener : listeners) {
          try {
            listener.onEvent(event);
          } catch (RuntimeException e) {
            LOG.warn("A room listener failed: %s", e);
          }
        }
      });
    } catch (RejectedExecutionException e) {
      LOG.debug("An event came after the room was closed");
    }
  }

  private void shutdown(String reason) {
    synchronized (lock) {
      if (closed) {
        return;
      }
      closed = true;
      host = false;
      pendingHellos.forEach(Conn::close);
      pendingHellos.clear();
      downlinks.values().forEach(Conn::close);
      downlinks.clear();
      if (uplink != null) {
        uplink.close();
      }
    }
    transport.unlisten(tag);
    timers.shutdownNow();
    fire(new RoomEvent.Closed(reason));
    events.shutdown();
  }

  private static void pause(long millis) {
    try {
      TimeUnit.MILLISECONDS.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  static String cleanText(String text, int maxBytes, String what) {
    String clean = text == null ? "" : text.strip();
    if (clean.isEmpty()) {
      throw new RoomException(what + " cannot be empty");
    }
    for (int i = 0; i < clean.length(); i++) {
      if (Character.isISOControl(clean.charAt(i))) {
        throw new RoomException(what + " cannot contain control characters");
      }
    }
    if (clean.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
      throw new RoomException(what + " is too long (more than " + maxBytes + " bytes)");
    }
    return clean;
  }

  /** A chat message may have several lines. */
  static String cleanMessage(String text, int maxBytes, String what) {
    String clean = text == null ? "" : text.strip();
    if (clean.isEmpty()) {
      throw new RoomException(what + " cannot be empty");
    }
    for (int i = 0; i < clean.length(); i++) {
      char c = clean.charAt(i);
      if (Character.isISOControl(c) && c != '\n') {
        throw new RoomException(what + " cannot contain control characters");
      }
    }
    if (clean.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
      throw new RoomException(what + " is too long (more than " + maxBytes + " bytes)");
    }
    return clean;
  }

  // ---- connections --------------------------------------------------------------------------------------------

  private record Frame(byte kind, byte[] body) {
  }

  /** One connection with a queue of frames that a thread of its own writes, so that a slow node cannot hold up others. */
  private final class Conn {
    final RoomTransport.Link link;
    final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(256);
    final TokenBucket bucket = new TokenBucket(options.messagesPerSecond, options.messageBurst, System::nanoTime);
    final DataInputStream in;
    volatile byte[] peerId;
    volatile long lastSeen;
    volatile boolean flushed;
    volatile boolean closing;
    volatile CompletableFuture<Void> welcomed;
    private boolean writerStarted;

    Conn(RoomTransport.Link link) {
      this.link = link;
      this.peerId = link.peerNodeId();
      this.in = new DataInputStream(link.in());
    }

    synchronized void startWriter() {
      if (writerStarted) {
        return;
      }
      writerStarted = true;
      Thread.ofPlatform().daemon().name("room-writer").start(() -> {
        try {
          while (true) {
            byte[] frame = queue.take();
            if (frame == END) {
              flushed = true;
              link.close();
              return;
            }
            link.out().write(frame);
            link.out().flush();
          }
        } catch (IOException e) {
          LOG.debug("A write to a room connection failed: %s", e.getMessage());
          link.close();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          link.close();
        }
      });
    }

    boolean send(byte kind, byte[] body) {
      if (closing) {
        return false;
      }
      byte[] frame = ByteBuffer.allocate(5 + body.length).putInt(1 + body.length).put(kind).put(body).array();
      if (!queue.offer(frame)) {
        LOG.warn("A member is not reading fast enough; its connection to the room is closed");
        close();
        return false;
      }
      return true;
    }

    Frame read() throws IOException {
      int length;
      try {
        length = in.readInt();
      } catch (EOFException e) {
        return null;
      }
      if (length < 1 || length > MAX_FRAME) {
        throw new IOException("A frame of " + length + " bytes is not allowed");
      }
      byte kind = in.readByte();
      byte[] body = new byte[length - 1];
      in.readFully(body);
      return new Frame(kind, body);
    }

    void closeAfterFlush() {
      closing = true;
      if (!queue.offer(END)) {
        link.close();
      }
    }

    void close() {
      closing = true;
      link.close();
    }
  }
}
