package com.example.jtorrent.room;

import com.example.jtorrent.util.Base32;

/**
 * One member of a room as the room knows it.
 *
 * @param nodeId the member's NodeId (32 bytes), which no one else can speak for
 * @param name the name the member gave when joining
 * @param order when the member joined, counted from 1: the lower, the longer the member has been there
 * @param present false while the member's connection is down and it has a chance to come back
 * @param host true for the member that runs the room now
 */
public record RoomMember(byte[] nodeId, String name, long order, boolean present, boolean host) {

  /** @return the NodeId as text, as it is shown and typed */
  public String nodeIdText() {
    return Base32.encode(nodeId);
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof RoomMember member && java.util.Arrays.equals(nodeId, member.nodeId)
        && name.equals(member.name) && order == member.order && present == member.present && host == member.host;
  }

  @Override
  public int hashCode() {
    return java.util.Arrays.hashCode(nodeId) * 31 + name.hashCode() + Long.hashCode(order);
  }

  @Override
  public String toString() {
    return "RoomMember[" + name + ", #" + order + (host ? ", host" : "") + (present ? "" : ", away") + "]";
  }
}
