package com.example.jtorrent.room;

/** Something that happened in a room. Listeners get these one at a time, in order, never under the room's lock. */
public sealed interface RoomEvent {

  /** A member came in (this node sees itself as one too, when it has joined). */
  record MemberJoined(RoomMember member) implements RoomEvent {
  }

  /** A member is gone for good: it left, or it was away for longer than the grace time. */
  record MemberLeft(RoomMember member, String reason) implements RoomEvent {
  }

  /** A member's connection went down or came back. */
  record PresenceChanged(RoomMember member) implements RoomEvent {
  }

  /** The room has another host. */
  record HostChanged(RoomMember host, long epoch) implements RoomEvent {
  }

  /** A chat message. */
  record Chat(RoomMember from, String text, long at) implements RoomEvent {
  }

  /** An emoji reaction. */
  record Reaction(RoomMember from, String emoji, long at) implements RoomEvent {
  }

  /** A message of a type the room does not interpret (other features, such as synced playback, use these). */
  record Message(RoomMember from, int type, byte[] body, boolean direct) implements RoomEvent {
  }

  /** This node lost its connection to the host and is trying again, or looking for the next host. */
  record Reconnecting() implements RoomEvent {
  }

  /** This node is connected to the host again (or became the host). */
  record Reconnected() implements RoomEvent {
  }

  /** This node is out of the room. */
  record Closed(String reason) implements RoomEvent {
  }

  /** The host told this node to slow down, or refused something. */
  record Notice(String text) implements RoomEvent {
  }
}
