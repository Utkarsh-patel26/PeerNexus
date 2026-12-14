package com.example.jtorrent.room;

/** The limits and timings of a room; the defaults are for the internet, tests shorten the times. */
public final class RoomOptions {

  int maxMembers = 32;
  int messagesPerSecond = 5;
  int messageBurst = 10;
  long heartbeatMillis = 5_000;
  long awayGraceMillis = 60_000;
  long hostRetryMillis = 8_000;
  long helloTimeoutMillis = 10_000;
  long dialTimeoutMillis = 8_000;
  long retryPauseMillis = 250;

  /** @return the defaults */
  public static RoomOptions defaults() {
    return new RoomOptions();
  }

  /**
   * How many members a room takes.
   *
   * @param value 2 or more
   * @return this
   */
  public RoomOptions maxMembers(int value) {
    this.maxMembers = Math.max(2, value);
    return this;
  }

  /**
   * How fast one member may send chat messages and reactions.
   *
   * @param perSecond messages a second, in the long run
   * @param burst messages in one go
   * @return this
   */
  public RoomOptions rate(int perSecond, int burst) {
    this.messagesPerSecond = Math.max(1, perSecond);
    this.messageBurst = Math.max(1, burst);
    return this;
  }

  /**
   * How often a member shows the host that it is there, and so how fast a dead connection is noticed (three beats).
   *
   * @param millis the time between two beats
   * @return this
   */
  public RoomOptions heartbeatMillis(long millis) {
    this.heartbeatMillis = Math.max(20, millis);
    return this;
  }

  /**
   * How long a member that lost its connection is kept as away before the room forgets it.
   *
   * @param millis the time
   * @return this
   */
  public RoomOptions awayGraceMillis(long millis) {
    this.awayGraceMillis = Math.max(50, millis);
    return this;
  }

  /**
   * How long a member tries to reach the host again (and then each candidate for the next host) before it moves on.
   *
   * @param millis the time
   * @return this
   */
  public RoomOptions hostRetryMillis(long millis) {
    this.hostRetryMillis = Math.max(50, millis);
    return this;
  }

  /**
   * How long a connection may take to say who it is, and how long a dial may take.
   *
   * @param helloMillis the time to say hello
   * @param dialMillis the time to reach the host
   * @return this
   */
  public RoomOptions timeouts(long helloMillis, long dialMillis) {
    this.helloTimeoutMillis = Math.max(50, helloMillis);
    this.dialTimeoutMillis = Math.max(50, dialMillis);
    return this;
  }

  /**
   * The pause between two tries to reach a host.
   *
   * @param millis the pause
   * @return this
   */
  public RoomOptions retryPauseMillis(long millis) {
    this.retryPauseMillis = Math.max(10, millis);
    return this;
  }
}
