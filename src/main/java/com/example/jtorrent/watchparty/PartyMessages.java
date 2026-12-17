package com.example.jtorrent.watchparty;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** The messages of a watch party and how they are written. Every length is checked when reading. */
final class PartyMessages {

  static final int PING = 96;
  static final int PONG = 97;
  static final int SOURCE = 98;
  static final int TIMELINE = 99;
  static final int BUFFERING = 100;
  /** The host tells one member that it may (or may no longer) control playback: one byte. */
  static final int GRANT = 101;
  /** A member the host allowed asks for a command: the action and one number. */
  static final int CONTROL = 102;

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

  static byte[] buffering(boolean waiting) {
    return new byte[] {(byte) (waiting ? 1 : 0)};
  }

  static Boolean readBuffering(byte[] body) {
    return body.length == 1 ? body[0] != 0 : null;
  }
}
