package com.example.jtorrent.watchparty;

/** How the members of a watch party reach each other. The real one is a room; tests use an in-memory network with delays. */
public interface PartyChannel {

  /** Receives what comes in. */
  interface Receiver {
    /**
     * A message came in.
     *
     * @param sender the sender's NodeId
     * @param type the message type
     * @param body the bytes
     * @param direct true if it was sent to this node alone, false if it went to every member
     */
    void message(byte[] sender, int type, byte[] body, boolean direct);

    /**
     * A member is connected (it joined, or came back); the host tells it where the party stands.
     *
     * @param nodeId the member
     */
    void memberReady(byte[] nodeId);

    /**
     * The host is another node now.
     *
     * @param iAmHost whether this node is the host
     */
    void hostChanged(boolean iAmHost);
  }

  /** @return true while this node is the host */
  boolean isHost();

  /** @return this node's NodeId */
  byte[] myNodeId();

  /** @return the NodeId of the host */
  byte[] hostNodeId();

  /**
   * Send to every other member.
   *
   * @param type the message type
   * @param body the bytes
   */
  void toAll(int type, byte[] body);

  /**
   * Send to the host (a member only).
   *
   * @param type the message type
   * @param body the bytes
   */
  void toHost(int type, byte[] body);

  /**
   * Send to one member (the host only).
   *
   * @param nodeId the member
   * @param type the message type
   * @param body the bytes
   * @return false if it is not connected
   */
  boolean toMember(byte[] nodeId, int type, byte[] body);

  /**
   * Set who gets what comes in.
   *
   * @param receiver the receiver
   */
  void setReceiver(Receiver receiver);
}
