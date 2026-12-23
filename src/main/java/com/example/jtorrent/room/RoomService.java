package com.example.jtorrent.room;

import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.RoomActivityEvent;
import com.example.jtorrent.identity.NodeIdentity;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The rooms this node is in: makes them, joins them, keeps the last messages of each for a window that opens late, and
 * tells the WebSocket what happens.
 */
public final class RoomService implements AutoCloseable {

  private static final int HISTORY = 100;

  private final NodeIdentity identity;
  private final RoomTransport transport;
  private final Supplier<List<URI>> relays;
  private final RoomOptions options;
  private final RelayConnector connector;
  private final Map<String, Tracked> rooms = new ConcurrentHashMap<>();

  /** Connects this node to the relays an invitation names, for a node that has none of its own. */
  @FunctionalInterface
  public interface RelayConnector {
    /**
     * Connect to the first relay that works.
     *
     * @param relays the http(s) addresses from the invitation
     * @throws java.io.IOException if none can be reached
     */
    void connect(List<URI> relays) throws java.io.IOException;
  }

  private volatile long relayWaitMillis = 20_000;

  private final java.util.concurrent.atomic.AtomicLong signalCounter = new java.util.concurrent.atomic.AtomicLong();

  private static final class Tracked {
    final Room room;
    final PartyConnection connection;
    final Deque<Map<String, Object>> history = new ArrayDeque<>();
    final CallSignal.Reassembler signals = new CallSignal.Reassembler();
    volatile RoomCode code;

    Tracked(Room room, PartyConnection connection) {
      this.connection = connection;
      this.room = room;
    }
  }

  /**
   * Create the service.
   *
   * @param identity this node
   * @param transport how nodes reach each other
   * @param relays the relays that go into the invitations of rooms made here (http or https addresses)
   * @param options limits and timings
   * @param connector connects to the relays of an invitation when this node has none, or null
   */
  public RoomService(NodeIdentity identity, RoomTransport transport, Supplier<List<URI>> relays,
      RoomOptions options, RelayConnector connector) {
    this.connector = connector;
    this.identity = identity;
    this.transport = transport;
    this.relays = relays;
    this.options = options;
  }

  /**
   * How long {@link #create} waits for this node's relay to connect: a node that has only just started is not connected
   * for a moment.
   *
   * @param millis the longest wait; 0 does not wait
   */
  public void waitForRelay(long millis) {
    this.relayWaitMillis = millis;
  }

  /** Whether the relay is connected, waiting up to the configured time for it. */
  private boolean awaitRelay() {
    long deadline = System.nanoTime() + relayWaitMillis * 1_000_000L;
    while (!transport.isReady()) {
      if (System.nanoTime() >= deadline) {
        return false;
      }
      try {
        Thread.sleep(25);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return true;
  }

  /**
   * The name used when none is given: not the name of the person using the computer, which nobody agreed to share.
   *
   * @return for example {@code Guest-4KQF}
   */
  public String defaultName() {
    return "Guest-" + com.example.jtorrent.util.Base32.encode(identity.nodeId()).substring(0, 4);
  }

  /** Told the id of every room this node stops hosting (it left, it handed the room over, or the room ended). */
  private volatile java.util.function.Consumer<String> hostingEnded = id -> { };

  /**
   * Be told when this node stops hosting a room, to let go of what only the host has.
   *
   * @param ended receives the room's id
   */
  public void onHostingEnded(java.util.function.Consumer<String> ended) {
    this.hostingEnded = ended;
  }

  /**
   * How this node could host right now, for a person to choose: through a relay on the internet, or on this network only.
   *
   * @return {@code relay} (its host name, or null), {@code relayConnected}, {@code localAddress} (or null) and
   *     {@code localProblem} (why this network does not do, or null)
   */
  public Map<String, Object> hosting() {
    Map<String, Object> out = new LinkedHashMap<>();
    List<URI> configured = relays.get();
    out.put("relay", configured.isEmpty() ? null : configured.get(0).getHost());
    out.put("relayConnected", !configured.isEmpty() && transport.isReady());
    try {
      out.put("localAddress", PartyConnection.localAddress().getHostAddress());
      out.put("localProblem", null);
    } catch (java.io.IOException e) {
      out.put("localAddress", null);
      out.put("localProblem", e.getMessage());
    }
    return out;
  }

  /** Use an existing web relay when configured. Otherwise host on the private LAN on demand. */
  public Room createParty(String name, String displayName, String relay) {
    return createParty(name, displayName, relay, null);
  }

  /**
   * Make a party. Which way it can be reached is never changed behind the back of the person who makes it: when the chosen
   * way does not work this fails and says so.
   *
   * @param mode {@code internet} (needs a relay), {@code local} (this network only, whatever relay is set up) or null for
   *     the relay when there is one and otherwise this network
   */
  public synchronized Room createParty(String name, String displayName, String relay, String mode) {
    if (mode != null && !mode.equals("internet") && !mode.equals("local")) {
      throw new RoomException("Host on the internet or on this network");
    }
    boolean local = "local".equals(mode);
    if (local && relay != null) {
      throw new RoomException("A party on this network does not use a relay");
    }
    List<URI> configured = local ? List.of() : relays.get();
    if ("internet".equals(mode) && relay == null && configured.isEmpty()) {
      throw new RoomException("Hosting on the internet needs a relay: enter one, or add it in Settings");
    }
    URI remote = null;
    if (relay != null) {
      try {
        var endpoint = com.example.jtorrent.relay.RelayEndpoint.parse(relay);
        URI input = URI.create(relay);
        if (!endpoint.scheme().equals("wss") || !endpoint.path().equals("/relay")
            || input.getUserInfo() != null || input.getQuery() != null || input.getFragment() != null) {
          throw new IllegalArgumentException();
        }
        remote = endpoint.linkAddress().orElseThrow();
      } catch (IllegalArgumentException e) {
        throw new RoomException("Enter a PeerNexus relay such as wss://your-relay.example/relay");
      }
    }
    if (!configured.isEmpty() && (remote == null || configured.contains(remote))) {
      return create(name, displayName);
    }
    if (!rooms.isEmpty()) {
      throw new RoomException("Leave the current party before hosting another one.");
    }
    PartyConnection connection = new PartyConnection(identity);
    try {
      URI address = remote;
      if (address == null) {
        address = connection.host(PartyConnection.localAddress());
      } else {
        connection.connect(List.of(address));
      }
      Room room = Room.create(identity, displayName == null ? defaultName() : displayName, name,
          List.of(address), connection, options);
      track(room, connection);
      return room;
    } catch (java.io.IOException | IllegalArgumentException e) {
      connection.close();
      throw new RoomException(e.getMessage(), e);
    } catch (RuntimeException e) {
      connection.close();
      throw e;
    }
  }

  /** A previous invitation's connection must never route a new invitation to the wrong host. */
  public synchronized Room joinParty(String link, String displayName) {
    if (!rooms.isEmpty()) {
      throw new RoomException("Leave the current party before joining another one.");
    }
    RoomLink parsed;
    if (RoomCode.looksLike(link)) {
      parsed = RoomCode.redeem(link, relays.get().stream().findFirst().orElse(null));
    } else {
      try {
        parsed = RoomLink.parse(link);
      } catch (RoomLinkException e) {
        throw new RoomException(e.getMessage(), e);
      }
    }
    if (!java.util.Collections.disjoint(relays.get(), parsed.relays())) {
      return join(parsed.peerNexus(), displayName);
    }
    PartyConnection connection = new PartyConnection(identity);
    try {
      connection.connect(parsed.relays());
      Room room = Room.join(parsed, identity, displayName == null ? defaultName() : displayName,
          connection, options);
      track(room, connection);
      return room;
    } catch (java.io.IOException | IllegalArgumentException e) {
      connection.close();
      throw new RoomException(e.getMessage(), e);
    } catch (RuntimeException e) {
      connection.close();
      throw e;
    }
  }

  /**
   * Make a room and host it.
   *
   * @param roomName the room's name, or null
   * @param displayName the name this node goes by, or null for the default
   * @return the room
   * @throws RoomException if no relay is set up, or the name is not allowed
   */
  public Room create(String roomName, String displayName) {
    List<URI> uris = relays.get();
    if (uris.isEmpty()) {
      throw new RoomException("A room needs a relay to be reached through: add one under relays in the settings");
    }
    if (!awaitRelay()) {
      throw new RoomException("This node is not connected to its relay yet; try again in a moment");
    }
    Room room = Room.create(identity, displayName == null ? defaultName() : displayName, roomName,
        uris.subList(0, Math.min(uris.size(), RoomLink.MAX_RELAYS)), transport, options);
    track(room);
    return room;
  }

  /**
   * Join a room by its invitation.
   *
   * @param link the link, in either form
   * @param displayName the name this node goes by, or null for the default
   * @return the room
   * @throws RoomException if the link is not usable, the room cannot be reached, or this node is in it already
   */
  public Room join(String link, String displayName) {
    RoomLink parsed;
    try {
      parsed = RoomLink.parse(link);
    } catch (RoomLinkException e) {
      throw new RoomException(e.getMessage(), e);
    }
    if (rooms.containsKey(parsed.idText())) {
      throw new RoomException("You are in this room already");
    }
    // a relay of the invitation that is this node's own is being connected to already: a second connection with the same
    // identity would make the relay end the first one, and whatever goes through it
    boolean own = !java.util.Collections.disjoint(relays.get(), parsed.relays());
    if (!own && !transport.isReady() && connector != null) {
      try {
        connector.connect(parsed.relays());
      } catch (java.io.IOException e) {
        throw new RoomException("The relay in the invitation could not be reached: " + e.getMessage(), e);
      }
    }
    if (!awaitRelay()) {
      throw new RoomException("This node is not connected to a relay yet; try again in a moment");
    }
    Room room = Room.join(parsed, identity, displayName == null ? defaultName() : displayName, transport, options);
    track(room);
    return room;
  }

  /**
   * A room this node is in.
   *
   * @param id the room's id
   * @return the room, or empty
   */
  public Optional<Room> room(String id) {
    return Optional.ofNullable(rooms.get(id)).map(tracked -> tracked.room);
  }

  /** @return every room this node is in */
  public List<Room> rooms() {
    return rooms.values().stream().map(tracked -> tracked.room).toList();
  }

  /**
   * Leave a room.
   *
   * @param id the room's id
   * @return false if this node was not in it
   */
  public boolean leave(String id) {
    Tracked tracked = rooms.remove(id);
    if (tracked == null) {
      return false;
    }
    endCode(tracked);
    hostingEnded.accept(id);
    try {
      tracked.room.leave();
    } finally {
      if (tracked.connection != null) {
        tracked.connection.close();
      }
    }
    return true;
  }

  /**
   * What a client needs to show a room.
   *
   * @param room the room
   * @return JSON-friendly data: members, the last messages and both forms of the invitation
   */
  public Map<String, Object> snapshot(Room room) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("id", room.id());
    out.put("name", room.name());
    out.put("host", room.isHost());
    Tracked tracked = rooms.get(room.id());
    out.put("localParty", tracked != null && tracked.connection != null && tracked.connection.local());
    out.put("epoch", room.epoch());
    out.put("locked", room.isLocked());
    out.put("closed", room.isClosed());
    out.put("connected", room.isConnected());
    byte[] offered = room.offeredTo();
    out.put("offeredTo", offered == null ? null : com.example.jtorrent.util.Base32.encode(offered));
    RoomCode code = tracked == null || !room.isHost() ? null : tracked.code;
    boolean valid = code != null && code.expiresAt() > System.currentTimeMillis();
    out.put("code", valid ? code.text() : null);
    out.put("codeExpiresAt", valid ? code.expiresAt() : null);
    RoomLink link = room.link();
    out.put("link", link.peerNexus());
    out.put("httpsLink", link.https());
    List<Object> members = new ArrayList<>();
    for (RoomMember member : room.members()) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("nodeId", member.nodeIdText());
      entry.put("name", member.name());
      entry.put("order", member.order());
      entry.put("present", member.present());
      entry.put("host", member.host());
      entry.put("me", java.util.Arrays.equals(member.nodeId(), room.myNodeId()));
      members.add(entry);
    }
    out.put("members", members);
    List<Object> messages = new ArrayList<>();
    if (tracked != null) {
      synchronized (tracked.history) {
        messages.addAll(tracked.history);
      }
    }
    out.put("messages", messages);
    return out;
  }

  /**
   * Send a call signal (a session description or network candidates) to one member of a room or to all of them.
   *
   * @param roomId the room
   * @param to the member's id in text form, or {@code *} for every other member
   * @param data the signal, text of up to {@value CallSignal#MAX_CHARS} characters
   * @throws RoomException if this node is not in the room, is not connected, or the signal is too long
   */
  public void signal(String roomId, String to, String data) {
    Tracked tracked = rooms.get(roomId);
    if (tracked == null) {
      throw new RoomException("You are not in that room");
    }
    for (byte[] piece : CallSignal.pack(to, data, signalCounter.incrementAndGet())) {
      tracked.room.sendToAll(CallSignal.TYPE, piece);
    }
  }

  /** The room message type of what a host asks of members (to mute). */
  public static final int MODERATION_TYPE = 101;

  private Tracked tracked(String roomId) {
    Tracked tracked = rooms.get(roomId);
    if (tracked == null) {
      throw new RoomException("You are not in that room");
    }
    return tracked;
  }

  /**
   * Ask a member to mute their microphone (host only). It is a request: their page mutes, and they can unmute.
   *
   * @param roomId the room
   * @param nodeIdText the member's NodeId
   * @throws RoomException if this node is not the host, or the member is not here
   */
  public void askToMute(String roomId, String nodeIdText) {
    Room room = tracked(roomId).room;
    if (!room.isHost()) {
      throw new RoomException("Only the host can ask someone to mute");
    }
    if (!room.sendTo(com.example.jtorrent.util.Base32.decode(nodeIdText), MODERATION_TYPE,
        "mute".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
      throw new RoomException("That person is not connected");
    }
  }

  /**
   * Remove a member from the room (host only).
   *
   * @param roomId the room
   * @param nodeIdText the member's NodeId
   * @throws RoomException if this node is not the host or the member is not in the room
   */
  public void remove(String roomId, String nodeIdText) {
    byte[] nodeId;
    try {
      nodeId = com.example.jtorrent.util.Base32.decode(nodeIdText);
    } catch (IllegalArgumentException e) {
      throw new RoomException("That is not a NodeId");
    }
    tracked(roomId).room.remove(nodeId);
  }

  /**
   * Lock or open the room (host only).
   *
   * @param roomId the room
   * @param locked true when nobody new may come in
   */
  public void setLocked(String roomId, boolean locked) {
    tracked(roomId).room.setLocked(locked);
  }

  /**
   * Ask a member to take over the room (host only); nothing changes until that person agrees.
   *
   * @param roomId the room
   * @param nodeIdText the member's NodeId, or null to take the offer back
   */
  public void offerHost(String roomId, String nodeIdText) {
    Room room = tracked(roomId).room;
    if (nodeIdText == null) {
      room.cancelOffer();
      return;
    }
    try {
      room.offerHost(com.example.jtorrent.util.Base32.decode(nodeIdText));
    } catch (IllegalArgumentException e) {
      throw new RoomException("That is not a NodeId", e);
    }
  }

  /**
   * Answer the host's offer to take over the room.
   *
   * @param roomId the room
   * @param accept true to become the host
   */
  public void answerOffer(String roomId, boolean accept) {
    tracked(roomId).room.answerOffer(accept);
  }

  /**
   * Make a short code for the invitation, good for ten minutes (host only). An earlier one ends.
   *
   * @param roomId the room
   */
  public void makeCode(String roomId) {
    Tracked tracked = tracked(roomId);
    if (!tracked.room.isHost()) {
      throw new RoomException("Only the host can make a room code");
    }
    endCode(tracked);
    RoomCode made = RoomCode.publish(tracked.room.link());
    synchronized (tracked) {
      tracked.code = made;
    }
    if (!tracked.room.isHost()) {
      endCode(tracked); // the room changed hands meanwhile
    }
  }

  /**
   * End the room's code now.
   *
   * @param roomId the room
   */
  public void endCode(String roomId) {
    endCode(tracked(roomId));
  }

  private static void endCode(Tracked tracked) {
    RoomCode old;
    synchronized (tracked) {
      old = tracked.code;
      tracked.code = null;
    }
    if (old != null) {
      Thread.ofVirtual().name("room-code-end").start(old::end); // a relay that does not answer must not hold up leaving
    }
  }

  /**
   * The ICE servers for a call in a room: what the room's relay hands out when it has a TURN server (credentials made
   * for this room, good for an hour or so), otherwise none. Nothing is invented and no public server is assumed.
   *
   * @param roomId the room
   * @return objects with {@code urls}, {@code username} and {@code credential}; empty when no relay offers TURN
   * @throws RoomException if this node is not in the room
   */
  public List<Map<String, Object>> iceServers(String roomId) {
    Map<String, Object> answer = askRelay(roomId, "/turn/" + roomId);
    List<Map<String, Object>> out = new ArrayList<>();
    if (answer != null && answer.get("iceServers") instanceof List<?> servers) {
      for (Object server : servers) {
        if (server instanceof Map<?, ?> map) {
          @SuppressWarnings("unchecked")
          Map<String, Object> typed = (Map<String, Object>) map;
          out.add(typed);
        }
      }
    }
    return out;
  }

  /**
   * How to join the room's LiveKit server (calls with many people): its address and a token for this node, from the
   * room's relay.
   *
   * @param roomId the room
   * @return {@code url} and {@code token}, or an empty map when no relay of the room has a LiveKit server
   * @throws RoomException if this node is not in the room
   */
  public Map<String, Object> sfu(String roomId) {
    Tracked tracked = rooms.get(roomId);
    String call = tracked == null ? roomId : tracked.room.callName();
    Map<String, Object> answer = askRelay(roomId, "/livekit/" + call + "/" + identity.nodeIdText());
    return answer != null && answer.get("url") instanceof String && answer.get("token") instanceof String
        ? Map.of("url", answer.get("url"), "token", answer.get("token")) : Map.of();
  }

  /** Ask the relays of the room, one after the other, for a path that only a relay that offers it answers. */
  @SuppressWarnings("unchecked")
  private Map<String, Object> askRelay(String roomId, String path) {
    Tracked tracked = rooms.get(roomId);
    if (tracked == null) {
      throw new RoomException("You are not in that room");
    }
    java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder()
        .connectTimeout(java.time.Duration.ofSeconds(3)).build();
    for (URI relay : tracked.room.link().relays()) {
      String scheme = switch (relay.getScheme()) {
        case "ws", "http" -> "http";
        case "wss", "https" -> "https";
        default -> null;
      };
      if (scheme == null || relay.getHost() == null) {
        continue;
      }
      try {
        URI address = new URI(scheme, null, relay.getHost(), relay.getPort(), path, null, null);
        java.net.http.HttpResponse<String> response = http.send(java.net.http.HttpRequest.newBuilder(address)
            .timeout(java.time.Duration.ofSeconds(5)).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200
            && com.example.jtorrent.util.Json.parse(response.body()) instanceof Map<?, ?> body) {
          return (Map<String, Object>) body;
        }
      } catch (java.io.IOException | java.net.URISyntaxException | RuntimeException e) {
        continue; // this relay does not answer; the next one may
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }
    return null;
  }

  @Override
  public void close() {
    for (String id : new ArrayList<>(rooms.keySet())) {
      leave(id);
    }
  }

  private void track(Room room) {
    track(room, null);
  }

  private void track(Room room, PartyConnection connection) {
    Tracked tracked = new Tracked(room, connection);
    rooms.put(room.id(), tracked);
    if (connection != null) {
      connection.onMoved(address -> {
        endCode(tracked); // it opens the old invitation
        room.movedTo(address);
      });
    }
    room.addListener(event -> onEvent(tracked, event));
  }

  private void onEvent(Tracked tracked, RoomEvent event) {
    Room room = tracked.room;
    Map<String, Object> message = new LinkedHashMap<>();
    message.put("room", room.id());
    switch (event) {
      case RoomEvent.Chat chat -> {
        message.put("event", "chat");
        message.put("from", chat.from().name());
        message.put("nodeId", chat.from().nodeIdText());
        message.put("text", chat.text());
        message.put("at", chat.at());
        remember(tracked, message);
      }
      case RoomEvent.Reaction reaction -> {
        message.put("event", "reaction");
        message.put("from", reaction.from().name());
        message.put("nodeId", reaction.from().nodeIdText());
        message.put("emoji", reaction.emoji());
        message.put("at", reaction.at());
        remember(tracked, message);
      }
      case RoomEvent.MemberJoined joined -> memberEvent(message, "joined", joined.member());
      case RoomEvent.MemberLeft left -> {
        memberEvent(message, "left", left.member());
        message.put("reason", left.reason());
      }
      case RoomEvent.PresenceChanged changed -> memberEvent(message, changed.member().present() ? "back" : "away",
          changed.member());
      case RoomEvent.HostChanged changed -> {
        memberEvent(message, "host", changed.host());
        message.put("epoch", changed.epoch());
        if (!room.isHost()) {
          endCode(tracked);
          hostingEnded.accept(room.id());
        }
      }
      case RoomEvent.HostOffer offer -> {
        memberEvent(message, "offer", offer.member());
        message.put("state", offer.state());
        message.put("text", offer.text());
        if (offer.state().equals("accepted")) {
          endCode(tracked);
          hostingEnded.accept(room.id());
        }
      }
      case RoomEvent.LockChanged changed -> message.put("event", changed.locked() ? "locked" : "unlocked");
      case RoomEvent.CallMoved moved -> message.put("event", "call-moved");
      case RoomEvent.Reconnecting reconnecting -> message.put("event", "reconnecting");
      case RoomEvent.Reconnected reconnected -> message.put("event", "reconnected");
      case RoomEvent.Notice notice -> {
        message.put("event", "notice");
        message.put("text", notice.text());
      }
      case RoomEvent.Closed closed -> {
        message.put("event", "closed");
        message.put("reason", closed.reason());
        endCode(tracked);
        hostingEnded.accept(room.id());
        if (rooms.remove(room.id(), tracked) && tracked.connection != null) {
          tracked.connection.close();
        }
      }
      case RoomEvent.Message other -> {
        if (other.type() == CallSignal.TYPE) {
          onSignal(tracked, other);
        } else if (other.type() == MODERATION_TYPE) {
          onModeration(tracked, other);
        }
        return; // the messages of other features are published by those features
      }
    }
    EventBus.getInstance().publish(new RoomActivityEvent(message));
  }

  private void onModeration(Tracked tracked, RoomEvent.Message message) {
    // only the host may ask, and only for something this page knows how to do
    if (!message.from().host() || !"mute".equals(new String(message.body(), java.nio.charset.StandardCharsets.UTF_8))) {
      return;
    }
    Map<String, Object> event = new LinkedHashMap<>();
    event.put("room", tracked.room.id());
    event.put("event", "moderation");
    event.put("action", "mute");
    event.put("from", message.from().nodeIdText());
    event.put("receiver", identity.nodeIdText());
    EventBus.getInstance().publish(new RoomActivityEvent(event));
  }

  private void onSignal(Tracked tracked, RoomEvent.Message message) {
    String me = com.example.jtorrent.util.Base32.encode(identity.nodeId());
    String from = message.from().nodeIdText();
    java.util.Optional<CallSignal.Signal> whole = tracked.signals.accept(from, message.body());
    if (whole.isEmpty() || !whole.get().isFor(me)) {
      return;
    }
    Map<String, Object> event = new LinkedHashMap<>();
    event.put("room", tracked.room.id());
    event.put("event", "signal");
    event.put("from", from);
    event.put("to", whole.get().to());
    event.put("receiver", me);
    event.put("data", whole.get().data());
    EventBus.getInstance().publish(new RoomActivityEvent(event));
  }

  private static void memberEvent(Map<String, Object> message, String kind, RoomMember member) {
    message.put("event", kind);
    message.put("name", member.name());
    message.put("nodeId", member.nodeIdText());
  }

  private static void remember(Tracked tracked, Map<String, Object> message) {
    synchronized (tracked.history) {
      tracked.history.addLast(Map.copyOf(message));
      while (tracked.history.size() > HISTORY) {
        tracked.history.removeFirst();
      }
    }
  }
}
