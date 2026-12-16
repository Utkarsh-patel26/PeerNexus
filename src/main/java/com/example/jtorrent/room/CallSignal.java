package com.example.jtorrent.room;

import com.example.jtorrent.util.Json;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Signalling for calls (session descriptions and network candidates of WebRTC) carried as room messages. A room message
 * holds 4000 bytes at most and a session description is longer, so a signal is sent in pieces and put together again.
 * Every piece travels end to end encrypted like any room message; the relay never sees it.
 */
public final class CallSignal {

  /** The room message type of call signalling. */
  public static final int TYPE = 100;
  /** The most characters of one signal. */
  public static final int MAX_CHARS = 60_000;
  /** Signals being put together at once, per sender, before the oldest is dropped. */
  public static final int MAX_WAITING = 8;
  private static final int PIECE_CHARS = 1_400;
  private static final int MAX_PIECES = MAX_CHARS / PIECE_CHARS + 2;

  private CallSignal() {
  }

  /**
   * A signal that has arrived whole.
   *
   * @param to the node it is for (its text form), or {@code *} for everyone in the room
   * @param data the text
   */
  public record Signal(String to, String data) {

    /**
     * Whether a node should act on this signal.
     *
     * @param nodeIdText the node's id in text form
     * @return true for a signal to everyone or to that node
     */
    public boolean isFor(String nodeIdText) {
      return to.equals("*") || to.equals(nodeIdText);
    }
  }

  /**
   * Cut a signal into room messages.
   *
   * @param to the node it is for, or {@code *}
   * @param data the text
   * @param id a number that tells this signal from the sender's others
   * @return the bodies to send, each within the room's limit
   * @throws RoomException if the text is longer than {@value #MAX_CHARS}
   */
  public static List<byte[]> pack(String to, String data, long id) {
    if (data.length() > MAX_CHARS) {
      throw new RoomException("The call signal is too long (more than " + MAX_CHARS + " characters)");
    }
    int count = Math.max(1, (data.length() + PIECE_CHARS - 1) / PIECE_CHARS);
    List<byte[]> pieces = new ArrayList<>(count);
    for (int part = 0; part < count; part++) {
      Map<String, Object> piece = new LinkedHashMap<>();
      piece.put("t", to);
      piece.put("i", id);
      piece.put("p", part);
      piece.put("n", count);
      piece.put("d", data.substring(part * PIECE_CHARS, Math.min(data.length(), (part + 1) * PIECE_CHARS)));
      byte[] body = Json.write(piece).getBytes(StandardCharsets.UTF_8);
      if (body.length > Room.MAX_BODY_BYTES) {
        throw new RoomException("The call signal does not fit a room message");
      }
      pieces.add(body);
    }
    return pieces;
  }

  /** Puts the pieces of signals back together, a sender at a time, in any order. */
  public static final class Reassembler {

    private final Map<String, Pending> pending = new LinkedHashMap<>();

    private static final class Pending {
      final String to;
      final String[] parts;
      int have;

      Pending(String to, int count) {
        this.to = to;
        this.parts = new String[count];
      }
    }

    /**
     * Take one piece.
     *
     * @param sender who sent it (anything that tells senders apart)
     * @param body the room message body
     * @return the whole signal when this was its last missing piece, otherwise empty; malformed pieces are ignored
     */
    public synchronized Optional<Signal> accept(String sender, byte[] body) {
      Map<?, ?> piece;
      try {
        Object parsed = Json.parse(new String(body, StandardCharsets.UTF_8));
        if (!(parsed instanceof Map<?, ?> map)) {
          return Optional.empty();
        }
        piece = map;
      } catch (RuntimeException e) {
        return Optional.empty();
      }
      Object to = piece.get("t");
      Object id = piece.get("i");
      Object part = piece.get("p");
      Object count = piece.get("n");
      Object data = piece.get("d");
      if (!(to instanceof String) || !(id instanceof Number) || !(part instanceof Number)
          || !(count instanceof Number) || !(data instanceof String)) {
        return Optional.empty();
      }
      int n = ((Number) count).intValue();
      int p = ((Number) part).intValue();
      if (n < 1 || n > MAX_PIECES || p < 0 || p >= n || ((String) data).length() > PIECE_CHARS) {
        return Optional.empty();
      }
      String key = sender + "/" + ((Number) id).longValue();
      Pending waiting = pending.get(key);
      if (waiting == null) {
        waiting = new Pending((String) to, n);
        pending.put(key, waiting);
        dropOldest(sender);
      } else if (waiting.parts.length != n) {
        return Optional.empty();
      }
      if (waiting.parts[p] == null) {
        waiting.parts[p] = (String) data;
        waiting.have++;
      }
      if (waiting.have < n) {
        return Optional.empty();
      }
      pending.remove(key);
      return Optional.of(new Signal(waiting.to, String.join("", waiting.parts)));
    }

    /** How many signals are waiting for more pieces. */
    public synchronized int waiting() {
      return pending.size();
    }

    private void dropOldest(String sender) {
      String prefix = sender + "/";
      List<String> mine = new ArrayList<>();
      for (String key : pending.keySet()) {
        if (key.startsWith(prefix)) {
          mine.add(key);
        }
      }
      while (mine.size() > MAX_WAITING) {
        pending.remove(mine.remove(0));
      }
    }
  }
}
