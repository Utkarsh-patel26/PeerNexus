package com.example.jtorrent.watchparty;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.RoomActivityEvent;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerService;
import com.example.jtorrent.room.Room;
import com.example.jtorrent.room.RoomEvent;
import com.example.jtorrent.room.RoomException;
import com.example.jtorrent.room.RoomService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The watch parties of this node: one per room that has one started. A party opens what the host attached through the
 * player service, so the file streams while it downloads, exactly as when playing alone.
 */
public final class WatchPartyService implements AutoCloseable {

  /** Adds a download for what a link, a magnet or a hash names and starts it. */
  @FunctionalInterface
  public interface Downloads {
    /**
     * Add it.
     *
     * @param locator a link, magnet, or the hash of a download this node has
     * @return the download's hash
     * @throws Exception if it cannot be added
     */
    String add(String locator) throws Exception;
  }

  private static final long METADATA_WAIT_MILLIS = 180_000;

  private final RoomService rooms;
  private final Supplier<PlayerService> player;
  private final Downloads downloads;
  private final Function<String, TorrentSession> sessions;
  private final Scheduler scheduler;
  private final WatchParty.Options options;
  private final Map<String, WatchParty> parties = new ConcurrentHashMap<>();

  /**
   * Create the service.
   *
   * @param rooms the rooms of this node
   * @param player gives the player service
   * @param downloads adds what a party watches
   * @param sessions finds a running download by its hash
   * @param scheduler the clock and timer
   * @param options the timing of a party
   */
  public WatchPartyService(RoomService rooms, Supplier<PlayerService> player, Downloads downloads,
      Function<String, TorrentSession> sessions, Scheduler scheduler, WatchParty.Options options) {
    this.rooms = rooms;
    this.player = player;
    this.downloads = downloads;
    this.sessions = sessions;
    this.scheduler = scheduler;
    this.options = options;
  }

  /**
   * The party of a room, started on first use.
   *
   * @param roomId the room's id
   * @return the party
   * @throws RoomException if this node is not in that room
   */
  public WatchParty party(String roomId) {
    Room room = rooms.room(roomId).orElseThrow(() -> new RoomException("You are not in that room"));
    return parties.computeIfAbsent(roomId, id -> {
      PlayerService service = player.get();
      WatchParty party = new WatchParty(new RoomChannel(room), new SessionBackend(service::current)::backendOrNull,
          this::open, scheduler, options);
      party.onChange(change -> {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("room", id);
        message.put("event", "watch");
        message.putAll(change);
        EventBus.getInstance().publish(new RoomActivityEvent(message));
      });
      room.addListener(event -> {
        if (event instanceof RoomEvent.Closed) {
          stop(id);
        }
      });
      return party;
    });
  }

  /**
   * Whether a room has a party.
   *
   * @param roomId the room's id
   * @return the party, or empty
   */
  public Optional<WatchParty> existing(String roomId) {
    return Optional.ofNullable(parties.get(roomId));
  }

  /**
   * What a client needs to show a room's party.
   *
   * @param roomId the room's id
   * @return JSON-friendly data
   */
  public Map<String, Object> snapshot(String roomId) {
    WatchParty party = party(roomId);
    Map<String, Object> out = new LinkedHashMap<>();
    Timeline line = party.timeline();
    out.put("host", rooms.room(roomId).map(Room::isHost).orElse(false));
    out.put("playing", line.playing());
    out.put("positionMs", party.expectedPositionMillis());
    out.put("speed", line.speed());
    out.put("synced", party.isSynced());
    out.put("clockOffsetMs", party.clockOffsetMillis());
    out.put("policy", party.policy().name());
    out.put("error", party.openError());
    out.put("canControl", party.canControl());
    out.put("controllers", party.controllerIds());
    out.put("queue", party.queueView());
    out.put("reactions", party.reactionView());
    return out;
  }

  /** Stop the party of a room that is left. */
  public void stop(String roomId) {
    WatchParty party = parties.remove(roomId);
    if (party != null) {
      party.close();
    }
  }

  @Override
  public void close() {
    parties.keySet().forEach(this::stop);
  }

  /** Open what the host attached: add the download, wait for its file list, and open the file paused at the start. */
  private void open(String locator, int fileIndex) throws Exception {
    String hash = downloads.add(locator);
    long deadline = System.nanoTime() + METADATA_WAIT_MILLIS * 1_000_000L;
    TorrentSession session = sessions.apply(hash);
    while (session != null && session.getTorrentFile() == null) {
      if (System.nanoTime() > deadline) {
        throw new PlayerException("The file list did not arrive: no one sharing this can be reached");
      }
      java.util.concurrent.TimeUnit.MILLISECONDS.sleep(250);
    }
    PlayerService service = player.get();
    service.play(hash, fileIndex, 0);
    service.pause();
  }
}
