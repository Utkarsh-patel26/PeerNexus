package com.example.jtorrent.watchparty;

import com.example.jtorrent.room.Room;
import com.example.jtorrent.room.RoomEvent;

/** A watch party over a room: its messages are the room's messages of types 96 and up. */
public final class RoomChannel implements PartyChannel {

  private final Room room;
  private volatile Receiver receiver;

  /**
   * Use a room.
   *
   * @param room the room
   */
  public RoomChannel(Room room) {
    this.room = room;
    room.addListener(this::onEvent);
  }

  private void onEvent(RoomEvent event) {
    Receiver target = receiver;
    if (target == null) {
      return;
    }
    switch (event) {
      case RoomEvent.Message message -> target.message(message.from().nodeId(), message.type(), message.body(),
          message.direct());
      case RoomEvent.MemberJoined joined -> target.memberReady(joined.member().nodeId());
      case RoomEvent.PresenceChanged changed -> {
        if (changed.member().present()) {
          target.memberReady(changed.member().nodeId());
        }
      }
      case RoomEvent.HostChanged changed -> target.hostChanged(room.isHost());
      default -> {
        // chat, reactions and the like are not this feature's
      }
    }
  }

  @Override
  public boolean isHost() {
    return room.isHost();
  }

  @Override
  public byte[] myNodeId() {
    return room.myNodeId();
  }

  @Override
  public byte[] hostNodeId() {
    return room.link().hostNodeId();
  }

  @Override
  public void toAll(int type, byte[] body) {
    room.sendToAll(type, body);
  }

  @Override
  public void toHost(int type, byte[] body) {
    room.sendToHost(type, body);
  }

  @Override
  public boolean toMember(byte[] nodeId, int type, byte[] body) {
    return room.sendTo(nodeId, type, body);
  }

  @Override
  public void setReceiver(Receiver receiver) {
    this.receiver = receiver;
  }
}
