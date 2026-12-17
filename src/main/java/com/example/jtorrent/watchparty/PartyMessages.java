package com.example.jtorrent.watchparty;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** The messages of a watch party and how they are written. Every length is checked when reading. */
final class PartyMessages {

  static final int PING = 96;
  static final int PONG = 97;
  static final int SOURCE = 98;
  static final int TIMELINE = 99;
  /**
   * A member tells the host that it waits for data. (Was 100, which is also the room's call signalling; the room delivers
   * every message to every feature, so the numbers of two features must never meet: see PartyTypesTest.)
   */
  static final int BUFFERING = 108;
  /** The host tells one member that it may (or may no longer) control playback: one byte. */
  static final int GRANT = 109;
  /** A member the host allowed asks for a command: the action and one number. */
  static final int CONTROL = 110;

  /** A member suggests a video for the queue (to the host): a {@link Source}. */
  static final int QUEUE_ADD = 103;
  /** A member votes for a queued video or takes the vote back (to the host): an item id and one byte. */
  static final int QUEUE_VOTE = 104;
  /** The host tells everybody what the queue holds: titles and who voted. */
  static final int QUEUE_STATE = 105;
  /** A member reacts at a moment of the video (to the host): the position and the emoji. */
  static final int REACT = 106;
  /** The host tells everybody about reactions at moments of the video: a batch, each with its sender. */
  static final int REACTED = 107;
  static final int MAX_EMOJI_BYTES = 32;
  static final int MAX_NODE_ID_BYTES = 64;

  static final int ACTION_PLAY = 1;
  static final int ACTION_PAUSE = 2;
  static final int ACTION_SEEK = 3;
  static final int ACTION_SPEED = 4;

  static final int MAX_LOCATOR_BYTES = 2000;
  static final int MAX_TITLE_BYTES = 120;

  private PartyMessages() {
  }

  /** What the party watches: a link or magnet to stream, and which file of it. */
  record Source(String locator, int fileIndex, String title) {
  }

  /** The state of the party with the policy: what a timeline message carries. */
  record State(Timeline timeline, BufferingPolicy policy) {
  }

  static byte[] ping(long t0) {
    return ByteBuffer.allocate(8).putLong(t0).array();
  }

  static byte[] pongBody(long t0, long t1, long t2) {
    return ByteBuffer.allocate(24).putLong(t0).putLong(t1).putLong(t2).array();
  }

  static long[] readPong(byte[] body) {
    if (body.length != 24) {
      return null;
    }
    ByteBuffer in = ByteBuffer.wrap(body);
    return new long[] {in.getLong(), in.getLong(), in.getLong()};
  }

  static Long readPing(byte[] body) {
    return body.length == 8 ? ByteBuffer.wrap(body).getLong() : null;
  }

  static byte[] source(Source source) {
    byte[] locator = source.locator().getBytes(StandardCharsets.UTF_8);
    byte[] title = source.title().getBytes(StandardCharsets.UTF_8);
    return ByteBuffer.allocate(4 + 2 + locator.length + 2 + title.length).putInt(source.fileIndex())
        .putShort((short) locator.length).put(locator).putShort((short) title.length).put(title).array();
  }

  static Source readSource(byte[] body) {
    try {
      ByteBuffer in = ByteBuffer.wrap(body);
      int file = in.getInt();
      int locatorLength = in.getShort() & 0xffff;
      if (locatorLength > MAX_LOCATOR_BYTES || locatorLength == 0 || file < 0) {
        return null;
      }
      byte[] locator = new byte[locatorLength];
      in.get(locator);
      int titleLength = in.getShort() & 0xffff;
      if (titleLength > MAX_TITLE_BYTES || titleLength > in.remaining()) {
        return null;
      }
      byte[] title = new byte[titleLength];
      in.get(title);
      return new Source(new String(locator, StandardCharsets.UTF_8), file, new String(title, StandardCharsets.UTF_8));
    } catch (java.nio.BufferUnderflowException e) {
      return null;
    }
  }

  static byte[] state(Timeline timeline, BufferingPolicy policy) {
    return ByteBuffer.allocate(8 + 1 + 8 + 8 + 8 + 1).putLong(timeline.seq()).put((byte) (timeline.playing() ? 1 : 0))
        .putLong(timeline.positionMillis()).putLong(timeline.atHostMillis()).putDouble(timeline.speed())
        .put((byte) policy.ordinal()).array();
  }

  static State readState(byte[] body) {
    if (body.length != 34) {
      return null;
    }
    ByteBuffer in = ByteBuffer.wrap(body);
    long seq = in.getLong();
    boolean playing = in.get() != 0;
    long position = in.getLong();
    long at = in.getLong();
    double speed = in.getDouble();
    int policy = in.get() & 0xff;
    if (seq < 0 || position < 0 || !(speed >= 0.25 && speed <= 4.0) || policy >= BufferingPolicy.values().length) {
      return null;
    }
    return new State(new Timeline(seq, playing, position, at, speed), BufferingPolicy.values()[policy]);
  }

  /** A command from a member the host allowed: what to do and its argument (a position in ms, or the speed times 1000). */
  record Control(int action, long argument) {
  }

  static byte[] control(int action, long argument) {
    return ByteBuffer.allocate(9).put((byte) action).putLong(argument).array();
  }

  static Control readControl(byte[] body) {
    if (body.length != 9) {
      return null;
    }
    ByteBuffer in = ByteBuffer.wrap(body);
    int action = in.get();
    long argument = in.getLong();
    boolean known = action >= ACTION_PLAY && action <= ACTION_SPEED;
    return known ? new Control(action, argument) : null;
  }

  static byte[] grant(boolean allowed) {
    return new byte[] {(byte) (allowed ? 1 : 0)};
  }

  static Boolean readGrant(byte[] body) {
    return body.length == 1 ? body[0] != 0 : null;
  }

  /** One line of the queue as everybody sees it: no locator, which only the host needs. */
  record QueueLine(long id, String title, byte[] addedBy, List<byte[]> voters) {
  }

  static byte[] vote(long id, boolean on) {
    return ByteBuffer.allocate(9).putLong(id).put((byte) (on ? 1 : 0)).array();
  }

  /** @return the item id and 1 or 0, or null when the body is not a vote */
  static long[] readVote(byte[] body) {
    if (body.length != 9) {
      return null;
    }
    ByteBuffer in = ByteBuffer.wrap(body);
    return new long[] {in.getLong(), in.get()};
  }

  static byte[] queue(List<QueueLine> lines) {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    java.io.DataOutputStream data = new java.io.DataOutputStream(out);
    try {
      data.writeByte(lines.size());
      for (QueueLine line : lines) {
        data.writeLong(line.id());
        byte[] title = line.title().getBytes(StandardCharsets.UTF_8);
        data.writeShort(title.length);
        data.write(title);
        data.writeByte(line.addedBy().length);
        data.write(line.addedBy());
        data.writeByte(line.voters().size());
        for (byte[] voter : line.voters()) {
          data.writeByte(voter.length);
          data.write(voter);
        }
      }
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e); // a byte array does not fail
    }
    return out.toByteArray();
  }

  /** @return the lines, or null when the body is not a well-formed queue */
  static List<QueueLine> readQueue(byte[] body) {
    try {
      ByteBuffer in = ByteBuffer.wrap(body);
      int count = in.get() & 0xff;
      if (count > WatchQueue.MAX_ITEMS) {
        return null;
      }
      List<QueueLine> lines = new java.util.ArrayList<>();
      for (int i = 0; i < count; i++) {
        long id = in.getLong();
        int titleLength = in.getShort() & 0xffff;
        if (titleLength > MAX_TITLE_BYTES) {
          return null;
        }
        byte[] title = new byte[titleLength];
        in.get(title);
        byte[] addedBy = nodeId(in);
        int voterCount = in.get() & 0xff;
        List<byte[]> voters = new java.util.ArrayList<>();
        for (int v = 0; v < voterCount; v++) {
          voters.add(nodeId(in));
        }
        lines.add(new QueueLine(id, new String(title, StandardCharsets.UTF_8), addedBy, voters));
      }
      return in.hasRemaining() ? null : lines;
    } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
      return null;
    }
  }

  private static byte[] nodeId(ByteBuffer in) {
    int length = in.get() & 0xff;
    if (length == 0 || length > MAX_NODE_ID_BYTES) {
      throw new IllegalArgumentException("node id length");
    }
    byte[] id = new byte[length];
    in.get(id);
    return id;
  }

  static byte[] react(long positionMillis, String emoji) {
    byte[] text = emoji.getBytes(StandardCharsets.UTF_8);
    return ByteBuffer.allocate(8 + 1 + text.length).putLong(positionMillis).put((byte) text.length).put(text).array();
  }

  /** @return the position and the emoji, or null when the body is not a reaction */
  static TimedReactions.Reaction readReact(byte[] body) {
    try {
      ByteBuffer in = ByteBuffer.wrap(body);
      long position = in.getLong();
      int length = in.get() & 0xff;
      if (position < 0 || length == 0 || length > MAX_EMOJI_BYTES || length != in.remaining()) {
        return null;
      }
      byte[] text = new byte[length];
      in.get(text);
      return new TimedReactions.Reaction(position, new String(text, StandardCharsets.UTF_8), new byte[0]);
    } catch (java.nio.BufferUnderflowException e) {
      return null;
    }
  }

  /** A batch for one video: its key, then each reaction with the sender. */
  static byte[] reacted(String video, List<TimedReactions.Reaction> reactions) {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    java.io.DataOutputStream data = new java.io.DataOutputStream(out);
    try {
      byte[] key = video.getBytes(StandardCharsets.UTF_8);
      data.writeShort(key.length);
      data.write(key);
      data.writeShort(reactions.size());
      for (TimedReactions.Reaction reaction : reactions) {
        data.writeLong(reaction.positionMillis());
        byte[] text = reaction.emoji().getBytes(StandardCharsets.UTF_8);
        data.writeByte(text.length);
        data.write(text);
        data.writeByte(reaction.from().length);
        data.write(reaction.from());
      }
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e); // a byte array does not fail
    }
    return out.toByteArray();
  }

  /** A batch read back: the video's key and its reactions. */
  record Reacted(String video, List<TimedReactions.Reaction> reactions) {
  }

  /** @return the batch, or null when the body is not a well-formed one */
  static Reacted readReacted(byte[] body) {
    try {
      ByteBuffer in = ByteBuffer.wrap(body);
      int keyLength = in.getShort() & 0xffff;
      if (keyLength == 0 || keyLength > MAX_LOCATOR_BYTES + 12) {
        return null;
      }
      byte[] key = new byte[keyLength];
      in.get(key);
      int count = in.getShort() & 0xffff;
      if (count > TimedReactions.MAX_PER_VIDEO) {
        return null;
      }
      List<TimedReactions.Reaction> reactions = new java.util.ArrayList<>();
      for (int i = 0; i < count; i++) {
        long position = in.getLong();
        int length = in.get() & 0xff;
        if (position < 0 || length == 0 || length > MAX_EMOJI_BYTES) {
          return null;
        }
        byte[] text = new byte[length];
        in.get(text);
        byte[] from = nodeId(in);
        reactions.add(new TimedReactions.Reaction(position, new String(text, StandardCharsets.UTF_8), from));
      }
      return in.hasRemaining() ? null : new Reacted(new String(key, StandardCharsets.UTF_8), reactions);
    } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
      return null;
    }
  }

  static byte[] buffering(boolean waiting) {
    return new byte[] {(byte) (waiting ? 1 : 0)};
  }

  static Boolean readBuffering(byte[] body) {
    return body.length == 1 ? body[0] != 0 : null;
  }
}
