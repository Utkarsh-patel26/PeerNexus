package com.example.jtorrent.watchparty;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.player.PlayerBackend;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.room.RoomException;
import com.example.jtorrent.watchparty.PartyMessages.Source;
import com.example.jtorrent.watchparty.PartyMessages.State;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Everybody in a room watches the same file at the same place. The host attaches a torrent or a share and gives the
 * commands (play, pause, seek, speed); every command says when it starts, a little ahead, in the host's time, and each
 * member works out its own time for that from a clock offset it measured with the host. Between commands every member
 * keeps its player on the line the host drew ({@link Timeline}): a small gap is closed by playing slightly faster or
 * slower, a big one by seeking.
 *
 * <p>
 * All the state is touched on one thread, the scheduler's, so no part of it needs a lock; calls from other threads are
 * handed over to it.
 */
public final class WatchParty implements AutoCloseable {

  /** The timing of a party. */
  public static final class Options {
    long leadMillis = 600;
    long tickMillis = 250;
    long stateMillis = 2000;
    long syncMillis = 3000;
    java.util.concurrent.Executor opener = task -> Thread.ofVirtual().name("watchparty-open").start(task);

    /**
     * How far ahead of the moment a command is given it starts: enough for it to reach everybody.
     *
     * @param millis the time
     * @return this
     */
    public Options leadMillis(long millis) {
      this.leadMillis = Math.max(0, millis);
      return this;
    }

    /**
     * How often each player is checked against the timeline.
     *
     * @param millis the time
     * @return this
     */
    public Options tickMillis(long millis) {
      this.tickMillis = Math.max(10, millis);
      return this;
    }

    /**
     * How often the host repeats the state for those who missed a command and for those who arrive late.
     *
     * @param millis the time
     * @return this
     */
    public Options stateMillis(long millis) {
      this.stateMillis = Math.max(50, millis);
      return this;
    }

    /**
     * Where a source is opened (it can take a while); tests open it where they are.
     *
     * @param executor runs the opening
     * @return this
     */
    public Options opener(java.util.concurrent.Executor executor) {
      this.opener = executor;
      return this;
    }

    /**
     * How often a member measures the clock offset again.
     *
     * @param millis the time
     * @return this
     */
    public Options syncMillis(long millis) {
      this.syncMillis = Math.max(50, millis);
      return this;
    }
  }

  /** Opens what the party watches in the local player, paused at the start; may take a while. */
  @FunctionalInterface
  public interface SourceOpener {
    /**
     * Open it.
     *
     * @param locator a link, magnet or hash that names it
     * @param fileIndex which file of it
     * @throws Exception if it cannot be opened
     */
    void open(String locator, int fileIndex) throws Exception;
  }

  private static final Logger LOG = Logger.getLogger("watchparty");
  private static final long PAUSED_TOLERANCE_MILLIS = 100;
  /** After a video from the queue starts, the next is not taken for this long, whatever the player still says. */
  private static final long ADVANCE_PAUSE_MILLIS = 5_000;
  /** A member's reactions are taken at most this often. */
  private static final long REACTION_GAP_MILLIS = 150;
  private static final int SYNC_BURST = 5;
  private static final long SYNC_BURST_GAP_MILLIS = 80;

  private final PartyChannel channel;
  private final Supplier<PlayerBackend> backend;
  private final SourceOpener opener;
  private final Scheduler clock;
  private final Options options;
  private final ClockSync sync = new ClockSync();
  private final List<Runnable> cancels = new ArrayList<>();
  private final Set<String> buffering = new HashSet<>();
  /** The members (node ids in hex) the host let control playback; the host's memory only, like the lock of a room. */
  private final Set<String> controllers = java.util.concurrent.ConcurrentHashMap.newKeySet();
  /** The host's queue of suggested videos (touched on the scheduler's thread only). */
  private final WatchQueue queue = new WatchQueue();
  /** What everybody sees of the queue: the host's own lines, or the last ones the host sent. */
  private volatile List<PartyMessages.QueueLine> queueShown = List.of();
  private long lastAdvanceMillis = Long.MIN_VALUE;
  /** Reactions at moments of videos, for the room's lifetime (what every member keeps; the host's copy is the master). */
  private final TimedReactions reactions = new TimedReactions();
  private final java.util.Map<String, Long> lastReactionAt = new java.util.HashMap<>();

  // touched on the scheduler's thread only
  private final List<Timeline> timelines = new ArrayList<>(List.of(Timeline.initial()));
  private long highestSeq;
  private BufferingPolicy policy = BufferingPolicy.PAUSE_ROOM;
  private Source source;
  private volatile String openError;
  private boolean autoPaused;
  private boolean reportedBuffering;
  private boolean forceNext = true;
  private boolean wasSynced;
  private double lastSpeed = 1.0;
  private volatile Timeline latest = Timeline.initial();
  private volatile long offset;
  private volatile boolean closed;
  private volatile boolean mayControl;
  private volatile java.util.function.Consumer<java.util.Map<String, Object>> listener = change -> { };

  /**
   * Start a party.
   *
   * @param channel how the members reach each other
   * @param backend gives the local player once something is open in it, or null before
   * @param opener opens a source in the local player
   * @param clock this computer's clock and timer
   * @param options the timing
   */
  public WatchParty(PartyChannel channel, Supplier<PlayerBackend> backend, SourceOpener opener, Scheduler clock,
      Options options) {
    this.channel = channel;
    this.backend = backend;
    this.opener = opener;
    this.clock = clock;
    this.options = options;
    channel.setReceiver(new PartyChannel.Receiver() {
      @Override
      public void message(byte[] sender, int type, byte[] body, boolean direct) {
        post(() -> onMessage(sender, type, body, direct));
      }

      @Override
      public void memberReady(byte[] nodeId) {
        post(() -> onMemberReady(nodeId));
      }

      @Override
      public void hostChanged(boolean iAmHost) {
        post(() -> onHostChanged(iAmHost));
      }
    });
    cancels.add(clock.every(options.tickMillis, () -> guarded(this::tick)));
    cancels.add(clock.every(options.stateMillis, () -> guarded(this::publish)));
    cancels.add(clock.every(options.syncMillis, () -> guarded(this::ping)));
    post(this::pingBurst);
  }

  // ---- what a caller can ask ---------------------------------------------------------------------------------

  /**
   * Be told when the party changes: a command arrives, or a source is attached. The map has {@code kind}
   * ({@code timeline} or {@code source}) and the details; the link of a source is not in it.
   *
   * @param changes receives each change, on the party's thread
   */
  public void onChange(java.util.function.Consumer<java.util.Map<String, Object>> changes) {
    this.listener = changes;
  }

  private void changed(String kind, java.util.Map<String, Object> details) {
    java.util.Map<String, Object> change = new java.util.LinkedHashMap<>();
    change.put("kind", kind);
    change.putAll(details);
    try {
      listener.accept(change);
    } catch (RuntimeException e) {
      LOG.warn("A listener of the watch party failed: %s", e);
    }
  }

  /** @return the line the party follows now (the host's last command) */
  public Timeline timeline() {
    return latest;
  }

  /** @return how far the host's clock is ahead of this one, in milliseconds */
  public long clockOffsetMillis() {
    return offset;
  }

  /** @return true once this node knows the host's clock well enough to follow it (always for the host) */
  public boolean isSynced() {
    return channel.isHost() || sync.isReady();
  }

  /** @return the position the party is at now, on the host's clock */
  public long expectedPositionMillis() {
    return latest.positionAt(hostNow());
  }

  /**
   * Attach what the room watches.
   *
   * @param locator a link, magnet or hash
   * @param fileIndex which file of it
   * @param title what to show
   * @throws RoomException if this node is not the host
   */
  public void attach(String locator, int fileIndex, String title) {
    requireHost();
    Source attached = new Source(locator, fileIndex, title == null ? "" : title);
    post(() -> {
      source = attached;
      autoPaused = false;
      changed("source", java.util.Map.of("title", attached.title(), "file", attached.fileIndex()));
      channel.toAll(PartyMessages.SOURCE, PartyMessages.source(attached));
      open(attached);
    });
  }

  /**
   * Let a member control playback (play, pause, seek, speed), or take that back. Only the host decides; what the host
   * attaches and the waiting policy stay the host's.
   *
   * @param nodeId the member
   * @param allowed whether it may
   */
  public void allowControl(byte[] nodeId, boolean allowed) {
    requireHost();
    if (Arrays.equals(nodeId, channel.myNodeId())) {
      return;
    }
    post(() -> {
      String key = HexFormat.of().formatHex(nodeId);
      if (allowed ? controllers.add(key) : controllers.remove(key)) {
        channel.toMember(nodeId, PartyMessages.GRANT, PartyMessages.grant(allowed));
      }
    });
  }

  /**
   * Suggest a video for the queue. The host's own suggestion goes in at once; a member's goes to the host.
   *
   * @param locator a link, magnet or hash
   * @param fileIndex which file of it
   * @param title what to show
   * @throws RoomException if the locator is empty or too long
   */
  public void queueAdd(String locator, int fileIndex, String title) {
    String clean = locator == null ? "" : locator.strip();
    if (clean.isEmpty() || clean.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > PartyMessages.MAX_LOCATOR_BYTES
        || fileIndex < 0) {
      throw new RoomException("Give a link, magnet or hash of a video (at most " + PartyMessages.MAX_LOCATOR_BYTES + " bytes)");
    }
    Source suggested = new Source(clean, fileIndex, shortTitle(title, clean));
    if (!channel.isHost()) {
      channel.toHost(PartyMessages.QUEUE_ADD, PartyMessages.source(suggested));
      return;
    }
    post(() -> addToQueue(suggested, channel.myNodeId()));
  }

  /**
   * React at the moment of the video the room is at now; everyone who watches this video in this room later sees the
   * reaction at the same moment.
   *
   * @param emoji what to send (an emoji, at most {@value PartyMessages#MAX_EMOJI_BYTES} bytes)
   * @throws RoomException if nothing is attached or the emoji is empty or too long
   */
  public void react(String emoji) {
    String clean = emoji == null ? "" : emoji.strip();
    int bytes = clean.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    if (clean.isEmpty() || bytes > PartyMessages.MAX_EMOJI_BYTES) {
      throw new RoomException("A reaction is one emoji (at most " + PartyMessages.MAX_EMOJI_BYTES + " bytes)");
    }
    if (source == null) {
      throw new RoomException("Nothing is attached to the room yet");
    }
    long position = Math.max(0, expectedPositionMillis());
    if (!channel.isHost()) {
      channel.toHost(PartyMessages.REACT, PartyMessages.react(position, clean));
      return;
    }
    post(() -> addReaction(new TimedReactions.Reaction(position, clean, channel.myNodeId())));
  }

  private String videoKey() {
    Source current = source;
    return current == null ? null : current.locator() + "#" + current.fileIndex();
  }

  /** The host keeps a reaction (a member's, rate limited) and tells everybody. */
  private void addReaction(TimedReactions.Reaction reaction) {
    String video = videoKey();
    if (video == null) {
      return;
    }
    String who = HexFormat.of().formatHex(reaction.from());
    long now = clock.nowMillis();
    Long last = lastReactionAt.get(who);
    if (last != null && now - last < REACTION_GAP_MILLIS) {
      return; // somebody holding a key down must not fill the room's memory
    }
    lastReactionAt.put(who, now);
    synchronized (reactions) {
      reactions.add(video, reaction);
    }
    changed("reaction", java.util.Map.of("emoji", reaction.emoji(), "positionMs", reaction.positionMillis()));
    channel.toAll(PartyMessages.REACTED, PartyMessages.reacted(video, List.of(reaction)));
  }

  /** @return the reactions to the video now attached, earliest moment first: position, emoji and sender */
  public List<java.util.Map<String, Object>> reactionView() {
    String video = videoKey();
    List<java.util.Map<String, Object>> view = new ArrayList<>();
    if (video == null) {
      return view;
    }
    for (TimedReactions.Reaction reaction : reactionsSnapshot(video)) {
      java.util.Map<String, Object> entry = new java.util.LinkedHashMap<>();
      entry.put("positionMs", reaction.positionMillis());
      entry.put("emoji", reaction.emoji());
      entry.put("from", com.example.jtorrent.util.Base32.encode(reaction.from()));
      view.add(entry);
    }
    return view;
  }

  private List<TimedReactions.Reaction> reactionsSnapshot(String video) {
    synchronized (reactions) {
      return reactions.of(video);
    }
  }

  /**
   * Vote for a queued video, or take the vote back.
   *
   * @param id the item's number
   * @param on whether this node wants it
   */
  public void queueVote(long id, boolean on) {
    if (!channel.isHost()) {
      channel.toHost(PartyMessages.QUEUE_VOTE, PartyMessages.vote(id, on));
      return;
    }
    post(() -> {
      if (queue.vote(id, channel.myNodeId(), on)) {
        publishQueue();
      }
    });
  }

  /**
   * Take a video out of the queue (host only).
   *
   * @param id the item's number
   * @throws RoomException if this node is not the host
   */
  public void queueRemove(long id) {
    requireHost();
    post(() -> {
      if (queue.remove(id)) {
        publishQueue();
      }
    });
  }

  /**
   * Play the top voted video of the queue now (host only): it is attached to the room and leaves the queue.
   *
   * @return whether there was one
   * @throws RoomException if this node is not the host
   */
  public boolean playNext() {
    requireHost();
    if (queueShown.isEmpty()) {
      return false;
    }
    post(this::advance);
    return true;
  }

  /** @return the queue as a client shows it: id, title, who suggested it, who voted, and whether this node voted */
  public List<java.util.Map<String, Object>> queueView() {
    String me = HexFormat.of().formatHex(channel.myNodeId());
    List<java.util.Map<String, Object>> view = new ArrayList<>();
    for (PartyMessages.QueueLine line : queueShown) {
      java.util.Map<String, Object> entry = new java.util.LinkedHashMap<>();
      entry.put("id", line.id());
      entry.put("title", line.title());
      entry.put("addedBy", com.example.jtorrent.util.Base32.encode(line.addedBy()));
      entry.put("votes", line.voters().size());
      entry.put("voters", line.voters().stream().map(com.example.jtorrent.util.Base32::encode).toList());
      entry.put("voted", line.voters().stream().anyMatch(v -> HexFormat.of().formatHex(v).equals(me)));
      view.add(entry);
    }
    return view;
  }

  private static String shortTitle(String title, String locator) {
    String text = title == null || title.isBlank() ? locator : title.strip();
    byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    if (bytes.length <= PartyMessages.MAX_TITLE_BYTES) {
      return text;
    }
    return new String(bytes, 0, PartyMessages.MAX_TITLE_BYTES - 3, java.nio.charset.StandardCharsets.UTF_8) + "...";
  }

  private void addToQueue(Source suggested, byte[] by) {
    try {
      queue.add(suggested, by);
      publishQueue();
    } catch (IllegalStateException e) {
      LOG.debug("A queue suggestion was refused: %s", e.getMessage());
    }
  }

  /** The host tells everybody what the queue holds now. */
  private void publishQueue() {
    List<PartyMessages.QueueLine> lines = new ArrayList<>();
    for (WatchQueue.Item item : queue.items()) {
      List<byte[]> voters = new ArrayList<>();
      for (String voter : item.voters()) {
        voters.add(HexFormat.of().parseHex(voter));
      }
      lines.add(new PartyMessages.QueueLine(item.id(), item.source().title(), HexFormat.of().parseHex(item.addedBy()), voters));
    }
    queueShown = lines;
    changed("queue", java.util.Map.of("count", lines.size()));
    channel.toAll(PartyMessages.QUEUE_STATE, PartyMessages.queue(lines));
  }

  /** On the scheduler's thread: attach the top voted video and take it out of the queue. */
  private boolean advance() {
    java.util.Optional<WatchQueue.Item> next = queue.top();
    if (next.isEmpty()) {
      return false;
    }
    queue.remove(next.get().id());
    publishQueue();
    Source attached = next.get().source();
    source = attached;
    autoPaused = false;
    lastAdvanceMillis = clock.nowMillis();
    changed("source", java.util.Map.of("title", attached.title(), "file", attached.fileIndex()));
    channel.toAll(PartyMessages.SOURCE, PartyMessages.source(attached));
    open(attached);
    return true;
  }

  /** @return the members the host allowed to control playback, as the text form of their node ids (empty on a guest) */
  public List<String> controllerIds() {
    return controllers.stream().map(hex -> com.example.jtorrent.util.Base32.encode(HexFormat.of().parseHex(hex))).sorted().toList();
  }

  /** @return whether this node may play, pause, seek and change the speed: the host, or a member the host allowed */
  public boolean canControl() {
    return channel.isHost() || mayControl;
  }

  /** A member the host allowed sends its command to the host, which carries it out for everybody. */
  private boolean forwarded(int action, long argument) {
    if (channel.isHost()) {
      return false;
    }
    if (!mayControl) {
      throw new RoomException("Only the host, or somebody the host allowed, controls playback");
    }
    channel.toHost(PartyMessages.CONTROL, PartyMessages.control(action, argument));
    return true;
  }

  /** Start or go on playing, a moment from now. */
  public void play() {
    if (forwarded(PartyMessages.ACTION_PLAY, 0)) {
      return;
    }
    post(() -> {
      autoPaused = false;
      Timeline from = newest();
      issue(true, from.positionAt(startAt()), from.speed());
    });
  }

  /** Pause, a moment from now. */
  public void pause() {
    if (forwarded(PartyMessages.ACTION_PAUSE, 0)) {
      return;
    }
    post(() -> {
      autoPaused = false;
      Timeline from = newest();
      issue(false, from.positionAt(startAt()), from.speed());
    });
  }

  /**
   * Go to a position, a moment from now.
   *
   * @param positionMillis where to
   */
  public void seek(long positionMillis) {
    if (forwarded(PartyMessages.ACTION_SEEK, Math.max(0, positionMillis))) {
      return;
    }
    post(() -> {
      Timeline from = newest();
      issue(from.playing(), Math.max(0, positionMillis), from.speed());
    });
  }

  /**
   * Change the speed for everybody, a moment from now.
   *
   * @param speed 0.25 to 4
   */
  public void speed(double speed) {
    if (!(speed >= 0.25 && speed <= 4.0)) {
      throw new RoomException("The speed must be between 0.25 and 4");
    }
    if (forwarded(PartyMessages.ACTION_SPEED, Math.round(speed * 1000))) {
      return;
    }
    post(() -> {
      Timeline from = newest();
      issue(from.playing(), from.positionAt(startAt()), speed);
    });
  }

  /**
   * Choose what the room does when somebody has to wait for data.
   *
   * @param chosen the policy
   */
  public void policy(BufferingPolicy chosen) {
    requireHost();
    post(() -> {
      policy = chosen;
      autoPaused = false;
      publish();
      applyPolicy();
    });
  }

  /** @return the policy now */
  public BufferingPolicy policy() {
    return policy;
  }

  @Override
  public void close() {
    closed = true;
    cancels.forEach(Runnable::run);
  }

  // ---- the party's thread ------------------------------------------------------------------------------------

  private void post(Runnable task) {
    if (!closed) {
      clock.at(clock.nowMillis(), () -> guarded(task));
    }
  }

  /** Run something on the party's thread; a failure is reported and must not stop the timers. */
  private void guarded(Runnable task) {
    if (closed) {
      return;
    }
    try {
      task.run();
    } catch (RuntimeException e) {
      LOG.warn("The watch party failed to handle something: %s", e);
    }
  }

  private void requireHost() {
    if (!channel.isHost()) {
      throw new RoomException("Only the host controls what the room watches");
    }
  }

  /** The time on the host's clock. */
  private long hostNow() {
    return channel.isHost() ? clock.nowMillis() : clock.nowMillis() + sync.offsetMillis();
  }

  private long startAt() {
    return hostNow() + options.leadMillis;
  }

  /** The newest line, which may not have started yet. */
  private Timeline newest() {
    return timelines.get(timelines.size() - 1);
  }

  /** The line in force at a time on the host's clock. */
  private Timeline current(long hostMillis) {
    Timeline found = timelines.get(0);
    for (Timeline candidate : timelines) {
      if (candidate.atHostMillis() <= hostMillis) {
        found = candidate;
      }
    }
    return found;
  }

  /** Make a command, and tell everybody. */
  private void issue(boolean playing, long positionMillis, double speed) {
    Timeline next = new Timeline(highestSeq + 1, playing, positionMillis, startAt(), speed);
    accept(next);
    publish();
  }

  /** Take a line in, if it is newer than the ones known, and make the player follow it when it starts. */
  private boolean accept(Timeline line) {
    if (line.seq() <= highestSeq) {
      return false; // a copy, or an older command that arrived late
    }
    highestSeq = line.seq();
    timelines.add(line);
    if (channel.isHost() || sync.isReady()) {
      long hostNow = hostNow();
      Timeline inForce = current(hostNow);
      timelines.removeIf(t -> t.atHostMillis() < inForce.atHostMillis());
    }
    latest = line;
    changed("timeline", java.util.Map.of("seq", line.seq(), "playing", line.playing(), "positionMs",
        line.positionMillis(), "speed", line.speed()));
    long local = line.atHostMillis() - (channel.isHost() ? 0 : sync.offsetMillis());
    clock.at(local, () -> post(() -> converge(true)));
    return true;
  }

  private void onMessage(byte[] sender, int type, byte[] body, boolean direct) {
    boolean fromHost = Arrays.equals(sender, channel.hostNodeId());
    switch (type) {
      case PartyMessages.PING -> {
        Long t0 = PartyMessages.readPing(body);
        if (channel.isHost() && direct && t0 != null) {
          long now = clock.nowMillis();
          channel.toMember(sender, PartyMessages.PONG, PartyMessages.pongBody(t0, now, now));
        }
      }
      case PartyMessages.PONG -> {
        long[] pong = PartyMessages.readPong(body);
        if (!channel.isHost() && fromHost && direct && pong != null) {
          sync.add(pong[0], pong[1], pong[2], clock.nowMillis());
          offset = sync.offsetMillis();
        }
      }
      case PartyMessages.SOURCE -> {
        Source received = PartyMessages.readSource(body);
        if (!channel.isHost() && fromHost && received != null && !received.equals(source)) {
          source = received;
          changed("source", java.util.Map.of("title", received.title(), "file", received.fileIndex()));
          open(received);
        }
      }
      case PartyMessages.TIMELINE -> {
        State state = PartyMessages.readState(body);
        if (!channel.isHost() && fromHost && state != null) {
          policy = state.policy();
          accept(state.timeline());
        }
      }
      case PartyMessages.BUFFERING -> {
        Boolean waiting = PartyMessages.readBuffering(body);
        if (channel.isHost() && direct && waiting != null) {
          setBuffering(HexFormat.of().formatHex(sender), waiting);
        }
      }
      case PartyMessages.QUEUE_ADD -> {
        Source suggested = PartyMessages.readSource(body);
        if (channel.isHost() && direct && suggested != null) {
          addToQueue(suggested, sender);
        }
      }
      case PartyMessages.QUEUE_VOTE -> {
        long[] vote = PartyMessages.readVote(body);
        if (channel.isHost() && direct && vote != null && queue.vote(vote[0], sender, vote[1] != 0)) {
          publishQueue();
        }
      }
      case PartyMessages.QUEUE_STATE -> {
        List<PartyMessages.QueueLine> lines = PartyMessages.readQueue(body);
        if (!channel.isHost() && fromHost && lines != null) {
          queueShown = lines;
          changed("queue", java.util.Map.of("count", lines.size()));
        }
      }
      case PartyMessages.REACT -> {
        TimedReactions.Reaction reaction = PartyMessages.readReact(body);
        if (channel.isHost() && direct && reaction != null) {
          addReaction(new TimedReactions.Reaction(reaction.positionMillis(), reaction.emoji(), sender));
        }
      }
      case PartyMessages.REACTED -> {
        PartyMessages.Reacted batch = PartyMessages.readReacted(body);
        if (!channel.isHost() && fromHost && batch != null) {
          for (TimedReactions.Reaction reaction : batch.reactions()) {
            synchronized (reactions) {
              reactions.add(batch.video(), reaction);
            }
          }
          changed("reaction", java.util.Map.of("count", batch.reactions().size()));
        }
      }
      case PartyMessages.GRANT -> {
        Boolean allowed = PartyMessages.readGrant(body);
        if (!channel.isHost() && fromHost && direct && allowed != null && allowed != mayControl) {
          mayControl = allowed;
          changed("control", java.util.Map.of("allowed", allowed));
        }
      }
      case PartyMessages.CONTROL -> {
        PartyMessages.Control command = PartyMessages.readControl(body);
        if (channel.isHost() && direct && command != null && controllers.contains(HexFormat.of().formatHex(sender))) {
          carryOut(command);
        }
      }
      default -> LOG.debug("The watch party ignored a message of type %s", type);
    }
  }

  /** The host does what a member it allowed asked for, the same as if the host had asked. */
  private void carryOut(PartyMessages.Control command) {
    switch (command.action()) {
      case PartyMessages.ACTION_PLAY -> play();
      case PartyMessages.ACTION_PAUSE -> pause();
      case PartyMessages.ACTION_SEEK -> seek(command.argument());
      default -> {
        double speed = command.argument() / 1000.0;
        if (speed >= 0.25 && speed <= 4.0) {
          speed(speed);
        }
      }
    }
  }

  private void onMemberReady(byte[] nodeId) {
    if (!channel.isHost() || Arrays.equals(nodeId, channel.myNodeId())) {
      return;
    }
    if (controllers.contains(HexFormat.of().formatHex(nodeId))) {
      channel.toMember(nodeId, PartyMessages.GRANT, PartyMessages.grant(true));
    }
    if (source != null) {
      channel.toMember(nodeId, PartyMessages.SOURCE, PartyMessages.source(source));
    }
    String video = videoKey();
    if (video != null) {
      List<TimedReactions.Reaction> earlier = reactionsSnapshot(video);
      if (!earlier.isEmpty()) {
        channel.toMember(nodeId, PartyMessages.REACTED, PartyMessages.reacted(video, earlier));
      }
    }
    if (!queue.isEmpty()) {
      channel.toMember(nodeId, PartyMessages.QUEUE_STATE, PartyMessages.queue(queueShown));
    }
    channel.toMember(nodeId, PartyMessages.TIMELINE, PartyMessages.state(newest(), policy));
  }

  private void onHostChanged(boolean iAmHost) {
    long old = sync.offsetMillis();
    boolean synced = sync.isReady();
    sync.reset();
    offset = 0;
    wasSynced = false;
    buffering.clear();
    controllers.clear(); // the new host starts with nobody allowed
    queue.clear(); // and with an empty queue
    synchronized (reactions) {
      reactions.clear(); // and no reactions
    }
    queueShown = List.of();
    if (mayControl) {
      mayControl = false;
      changed("control", java.util.Map.of("allowed", false));
    }
    forceNext = true;
    if (iAmHost) {
      // the lines are in the old host's time; they are this node's own time from now on
      List<Timeline> rebased = new ArrayList<>();
      for (Timeline line : timelines) {
        rebased.add(new Timeline(line.seq(), line.playing(), line.positionMillis(),
            synced ? line.atHostMillis() - old : line.atHostMillis(), line.speed()));
      }
      timelines.clear();
      timelines.addAll(rebased);
      Timeline from = newest();
      issue(from.playing(), from.positionAt(startAt()), from.speed());
    } else {
      pingBurst();
    }
  }

  private void publish() {
    if (channel.isHost()) {
      channel.toAll(PartyMessages.TIMELINE, PartyMessages.state(newest(), policy));
    }
  }

  private void pingBurst() {
    if (channel.isHost()) {
      return;
    }
    for (int i = 0; i < SYNC_BURST; i++) {
      clock.at(clock.nowMillis() + i * SYNC_BURST_GAP_MILLIS, () -> post(this::ping));
    }
  }

  private void ping() {
    if (channel.isHost() || closed) {
      return;
    }
    try {
      channel.toHost(PartyMessages.PING, PartyMessages.ping(clock.nowMillis()));
    } catch (RoomException e) {
      LOG.debug("A clock measurement could not be sent yet: %s", e.getMessage());
    }
  }

  /** @return why what the room watches could not be opened here, or null when nothing is wrong */
  public String openError() {
    return openError;
  }

  /** Open what the room watches again, after it failed here. The others are not touched. */
  public void retryOpen() {
    post(() -> {
      if (source != null) {
        open(source);
      }
    });
  }

  private void open(Source wanted) {
    if (openError != null) {
      openError = null;
      changed("error", java.util.Collections.singletonMap("error", null));
    }
    options.opener.execute(() -> {
      try {
        opener.open(wanted.locator(), wanted.fileIndex());
        post(() -> {
          forceNext = true;
          converge(true);
        });
      } catch (Exception e) {
        LOG.warn("The source of the watch party could not be opened: %s", e.getMessage());
        post(() -> {
          if (source != null && source.equals(wanted)) { // a failure of what was replaced meanwhile is nobody's concern
            openError = e.getMessage() == null ? "The video could not be opened" : e.getMessage();
            changed("error", java.util.Map.of("error", openError));
          }
        });
      }
    });
  }

  private void tick() {
    if (closed) {
      return;
    }
    if (!channel.isHost() && sync.isReady() && !wasSynced) {
      wasSynced = true;
      forceNext = true; // the first time the clock is known the player is put where the party is
    }
    PlayerBackend player = backend.get();
    if (player != null) {
      boolean waiting = player.isBuffering();
      if (waiting != reportedBuffering) {
        reportedBuffering = waiting;
        if (channel.isHost()) {
          setBuffering(HexFormat.of().formatHex(channel.myNodeId()), waiting);
        } else {
          try {
            channel.toHost(PartyMessages.BUFFERING, PartyMessages.buffering(waiting));
          } catch (RoomException e) {
            LOG.debug("The wait for data could not be reported: %s", e.getMessage());
          }
        }
      }
    }
    boolean force = forceNext;
    forceNext = false;
    converge(force);
  }

  private void setBuffering(String member, boolean waiting) {
    boolean changed = waiting ? buffering.add(member) : buffering.remove(member);
    if (changed) {
      applyPolicy();
    }
  }

  /** The host's answer to someone waiting for data. */
  private void applyPolicy() {
    if (!channel.isHost() || policy != BufferingPolicy.PAUSE_ROOM) {
      return;
    }
    Timeline from = newest();
    if (!buffering.isEmpty() && from.playing() && !autoPaused) {
      autoPaused = true;
      issue(false, from.positionAt(startAt()), from.speed());
    } else if (buffering.isEmpty() && autoPaused) {
      autoPaused = false;
      issue(true, from.positionAt(startAt()), from.speed());
    }
  }

  /** Put the local player where the party is, and playing or paused as the party is. */
  private void converge(boolean force) {
    PlayerBackend player = backend.get();
    if (player == null || !channel.isHost() && !sync.isReady()) {
      return;
    }
    PlayerState state = player.state();
    if (state == PlayerState.ENDED && channel.isHost() && !queue.isEmpty()
        && clock.nowMillis() - lastAdvanceMillis > ADVANCE_PAUSE_MILLIS) {
      advance(); // the video is over: the top voted one plays next
      return;
    }
    if (state == PlayerState.IDLE || state == PlayerState.LOADING || state == PlayerState.FAILED
        || state == PlayerState.ENDED) {
      return;
    }
    long hostNow = hostNow();
    Timeline line = current(hostNow);
    long expected = line.positionAt(hostNow);
    long actual = player.positionMillis();
    try {
      if (!line.playing()) {
        if (state == PlayerState.PLAYING) {
          player.pause();
        }
        if (force || Math.abs(actual - expected) > PAUSED_TOLERANCE_MILLIS) {
          player.seek(expected);
        }
        speedTo(player, line.speed());
        return;
      }
      if (player.isBuffering()) {
        return; // a laggard: it is the policy's business, and it catches up when its data arrives
      }
      if (state == PlayerState.PAUSED) {
        if (force || Math.abs(actual - expected) > PAUSED_TOLERANCE_MILLIS) {
          player.seek(expected);
        }
        speedTo(player, line.speed());
        player.play();
        return;
      }
      long gap = actual - expected;
      if (force && Math.abs(gap) > PAUSED_TOLERANCE_MILLIS) {
        player.seek(expected);
        speedTo(player, line.speed());
        return;
      }
      switch (DriftController.decide(actual, expected, line.speed())) {
        case DriftController.Action.Seek seek -> {
          player.seek(expected);
          speedTo(player, line.speed());
        }
        case DriftController.Action.Speed speed -> speedTo(player, speed.speed());
      }
    } catch (PlayerException e) {
      LOG.warn("The player could not follow the watch party: %s", e.getMessage());
    }
  }

  private void speedTo(PlayerBackend player, double speed) throws PlayerException {
    if (Math.abs(speed - lastSpeed) > 0.002) {
      player.setSpeed(speed);
      lastSpeed = speed;
    }
  }
}
