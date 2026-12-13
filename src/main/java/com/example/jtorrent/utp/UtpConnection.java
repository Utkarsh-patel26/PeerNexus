package com.example.jtorrent.utp;

import java.io.IOException;
import java.net.ConnectException;
import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import java.util.concurrent.locks.Condition;

/**
 * The state of one uTP connection (BEP 29): sequence and ack numbers, the send and reorder buffers, RTT/RTO
 * estimation, retransmission and the LEDBAT congestion window. Every method runs under the multiplexer's lock.
 */
final class UtpConnection {

  enum State { SYN_SENT, CONNECTED, FAILED, CLOSED }

  /** LEDBAT target queuing delay. */
  static final long TARGET_DELAY_MICROS = 100_000;
  /** LEDBAT gain: the most the window grows in one round trip. */
  static final long MAX_WINDOW_GROWTH_PER_RTT = 3_000;
  /** Smallest packet payload worth sending while other packets are in flight. */
  static final int MIN_PAYLOAD = 150;
  /** Smallest congestion window. */
  static final long MIN_WINDOW = MIN_PAYLOAD;
  /** Largest congestion window. */
  static final long MAX_WINDOW = 4L << 20;
  /** Bytes a connection buffers on the receiving side; the advertised window is what is left of it. */
  static final int RECEIVE_BUFFER = 1 << 20;
  /** Bytes a writer may queue (unsent plus unacknowledged) before it waits. */
  static final int SEND_BUFFER = 1 << 20;
  /** First retransmission timeout, before any RTT sample. */
  static final long INITIAL_RTO_MICROS = 1_000_000;
  /** Lowest retransmission timeout. */
  static final long MIN_RTO_MICROS = 500_000;
  /** Highest retransmission timeout. */
  static final long MAX_RTO_MICROS = 60_000_000;
  /** SYN retransmissions before a dial fails. */
  static final int MAX_SYN_RETRIES = 3;
  /** Timeouts in a row before an established connection is given up. */
  static final int MAX_TIMEOUTS = 7;
  /** A connection with nothing to send says it is alive this often. */
  static final long KEEPALIVE_MICROS = 29_000_000;
  /** A connection that hears nothing for this long is gone. */
  static final long IDLE_TIMEOUT_MICROS = 120_000_000;
  /** Base delay is the lowest delay seen over this long (two buckets of one minute). */
  static final long BASE_DELAY_BUCKET_MICROS = 60_000_000;
  /** Duplicate acks or selectively acked later packets that trigger a fast retransmit. */
  static final int FAST_RETRANSMIT_THRESHOLD = 3;
  /** Most out-of-order packets held. */
  static final int MAX_REORDER = 1024;

  /** A sent packet that is not yet acknowledged. */
  static final class Outgoing {
    final int type;
    final int seq;
    final byte[] payload;
    long sentMicros;
    int transmissions;
    boolean inFlight;
    boolean fastResent;

    Outgoing(int type, int seq, byte[] payload) {
      this.type = type;
      this.seq = seq;
      this.payload = payload;
    }
  }

  final UtpMultiplexer mux;
  final InetSocketAddress remote;
  final int recvId;
  final int sendId;
  final Condition changed;
  State state;
  IOException failure;

  int seqNr;
  int ackNr;
  final LinkedHashMap<Integer, Outgoing> outgoing = new LinkedHashMap<>();
  long bytesInFlight;
  int packetsInFlight;
  final ArrayDeque<byte[]> sendQueue = new ArrayDeque<>();
  int sendQueueOffset;
  long sendQueued;
  boolean flushRequested;
  boolean finPending;
  boolean finSent;

  final TreeMap<Integer, byte[]> reorder = new TreeMap<>();
  long reorderBytes;
  final ArrayDeque<byte[]> readable = new ArrayDeque<>();
  int readableOffset;
  long readableBytes;
  int eofSeq = -1;
  boolean eof;
  boolean closedByUser;
  boolean windowWasClosed;

  long maxWindow;
  long slowStartThreshold = MAX_WINDOW;
  boolean slowStart = true;
  long peerWindow = RECEIVE_BUFFER;
  long rttMicros;
  long rttVarMicros;
  long rtoMicros = INITIAL_RTO_MICROS;
  long timeoutAtMicros;
  int timeouts;
  int synRetries;
  int duplicateAcks;
  int lastAckReceived = -1;
  long lastLossDecreaseMicros;
  long replyMicros;
  long lastSendMicros;
  long lastReceiveMicros;
  long baseDelayCurrent = -1;
  long baseDelayPrevious = -1;
  long baseDelayBucketStart;
  long lastDelayMicros;

  UtpConnection(UtpMultiplexer mux, InetSocketAddress remote, int recvId, int sendId, State state, long now) {
    this.mux = mux;
    this.remote = remote;
    this.recvId = recvId & 0xffff;
    this.sendId = sendId & 0xffff;
    this.state = state;
    this.changed = mux.lock.newCondition();
    this.maxWindow = 2L * payloadLimit();
    this.lastReceiveMicros = now;
    this.lastSendMicros = now;
    this.baseDelayBucketStart = now;
  }

  /** The largest payload for the path: 1400-byte datagrams over IPv4, 1280 over IPv6 (its minimum MTU). */
  int payloadLimit() {
    boolean ipv6 = remote.getAddress() instanceof Inet6Address;
    return ipv6 ? 1280 - 40 - 8 - UtpPacket.HEADER_SIZE : 1400 - 20 - 8 - UtpPacket.HEADER_SIZE;
  }

  long advertisedWindow() {
    return Math.max(0, RECEIVE_BUFFER - readableBytes - reorderBytes);
  }

  // ---------------------------------------------------------------- sending

  void send(int type, int seq, byte[] payload, long now) {
    byte[] sack = type == UtpPacket.ST_STATE || type == UtpPacket.ST_DATA ? selectiveAck() : null;
    UtpPacket packet = new UtpPacket(type, type == UtpPacket.ST_SYN ? recvId : sendId, now & 0xffffffffL,
        replyMicros, type == UtpPacket.ST_SYN ? RECEIVE_BUFFER : advertisedWindow(), seq,
        type == UtpPacket.ST_SYN ? 0 : ackNr, sack, payload);
    lastSendMicros = now;
    mux.transmit(packet, remote);
  }

  void sendAck(long now) {
    windowWasClosed = advertisedWindow() < payloadLimit();
    send(UtpPacket.ST_STATE, seqNr, null, now);
  }

  /** The selective-ACK bitmask of held out-of-order packets, or null when nothing is held. */
  byte[] selectiveAck() {
    if (reorder.isEmpty()) {
      return null;
    }
    int highest = 0;
    for (int seq : reorder.keySet()) {
      highest = Math.max(highest, (seq - ackNr - 2) & 0xffff);
    }
    int bytes = Math.min(((highest / 32) + 1) * 4, 252);
    byte[] mask = new byte[bytes];
    for (int seq : reorder.keySet()) {
      int bit = (seq - ackNr - 2) & 0xffff;
      if (bit < bytes * 8) {
        mask[bit >> 3] |= (byte) (1 << (bit & 7));
      }
    }
    return mask;
  }

  void startConnect(long now) {
    Outgoing syn = new Outgoing(UtpPacket.ST_SYN, seqNr, new byte[0]);
    seqNr = (seqNr + 1) & 0xffff;
    outgoing.put(syn.seq, syn);
    transmit(syn, now);
  }

  private void transmit(Outgoing packet, long now) {
    if (packetsInFlight == 0) {
      timeoutAtMicros = now + rtoMicros;
    }
    packet.sentMicros = now;
    packet.transmissions++;
    if (!packet.inFlight) {
      packet.inFlight = true;
      packetsInFlight++;
      bytesInFlight += packet.payload.length;
    }
    send(packet.type, packet.seq, packet.payload, now);
  }

  /** Queue bytes from a writer. */
  void enqueue(byte[] data) {
    sendQueue.add(data);
    sendQueued += data.length;
  }

  long window() {
    return Math.min(maxWindow, peerWindow);
  }

  /** Send what the window allows: retransmissions first, then new data, then the FIN when everything is queued. */
  void pump(long now) {
    if (state != State.CONNECTED) {
      return;
    }
    for (Outgoing packet : outgoing.values()) {
      if (packet.inFlight) {
        continue;
      }
      if (bytesInFlight > 0 && bytesInFlight + packet.payload.length > window()) {
        return;
      }
      transmit(packet, now);
    }
    int limit = payloadLimit();
    while (sendQueued > 0 && (sendQueued >= limit || flushRequested || finPending)) {
      long free = window() - bytesInFlight;
      int size;
      if (free >= Math.min(limit, sendQueued)) {
        size = (int) Math.min(limit, sendQueued);
      } else if (bytesInFlight == 0) {
        // never stall: one packet goes out even when the window is smaller than it
        size = (int) Math.min(sendQueued, Math.max(MIN_PAYLOAD, Math.min(limit, free)));
      } else {
        return;
      }
      Outgoing packet = new Outgoing(UtpPacket.ST_DATA, seqNr, take(size));
      seqNr = (seqNr + 1) & 0xffff;
      outgoing.put(packet.seq, packet);
      transmit(packet, now);
    }
    if (sendQueued == 0) {
      flushRequested = false;
      if (finPending && !finSent) {
        finSent = true;
        Outgoing fin = new Outgoing(UtpPacket.ST_FIN, seqNr, new byte[0]);
        seqNr = (seqNr + 1) & 0xffff;
        outgoing.put(fin.seq, fin);
        transmit(fin, now);
      }
    }
    changed.signalAll();
  }

  private byte[] take(int size) {
    byte[] out = new byte[size];
    int at = 0;
    while (at < size) {
      byte[] head = sendQueue.peek();
      int n = Math.min(size - at, head.length - sendQueueOffset);
      System.arraycopy(head, sendQueueOffset, out, at, n);
      at += n;
      sendQueueOffset += n;
      if (sendQueueOffset == head.length) {
        sendQueue.poll();
        sendQueueOffset = 0;
      }
    }
    sendQueued -= size;
    return out;
  }

  // ---------------------------------------------------------------- receiving

  void receive(UtpPacket packet, long now) {
    lastReceiveMicros = now;
    replyMicros = (now - packet.timestampMicros()) & 0xffffffffL;
    peerWindow = packet.windowSize();
    if (packet.type() == UtpPacket.ST_RESET) {
      fail(new SocketException("Connection reset by the other side"));
      return;
    }
    if (state == State.SYN_SENT) {
      if (packet.type() != UtpPacket.ST_STATE) {
        return;
      }
      // the answer to the SYN: the other side's first data packet will carry this sequence number
      ackNr = (packet.seqNr() - 1) & 0xffff;
      state = State.CONNECTED;
    }
    if (state != State.CONNECTED) {
      return;
    }
    if (packet.type() == UtpPacket.ST_SYN) {
      sendAck(now); // our answer was lost: the SYN came again
      return;
    }
    handleAck(packet, now);
    if (packet.type() == UtpPacket.ST_DATA || packet.type() == UtpPacket.ST_FIN) {
      handleData(packet, now);
    }
    pump(now);
    changed.signalAll();
  }

  private void handleData(UtpPacket packet, long now) {
    int seq = packet.seqNr();
    int distance = (seq - ackNr - 1) & 0xffff;
    if (distance >= 0x8000 || eofSeq >= 0 && ((seq - eofSeq) & 0xffff) < 0x8000 && seq != eofSeq) {
      sendAck(now); // a duplicate (or something past the end): say again what has arrived
      return;
    }
    if (packet.type() == UtpPacket.ST_FIN) {
      eofSeq = seq;
    }
    if (distance == 0) {
      deliver(packet);
      while (!reorder.isEmpty() && reorder.containsKey((ackNr + 1) & 0xffff)) {
        byte[] held = reorder.remove((ackNr + 1) & 0xffff);
        reorderBytes -= held.length;
        ackNr = (ackNr + 1) & 0xffff;
        append(held);
        checkEof();
      }
    } else if (distance < MAX_REORDER && !reorder.containsKey(seq)
        && packet.payload().length <= advertisedWindow()) {
      reorder.put(seq, packet.payload());
      reorderBytes += packet.payload().length;
    }
    sendAck(now);
  }

  private void deliver(UtpPacket packet) {
    ackNr = packet.seqNr();
    append(packet.payload());
    checkEof();
  }

  private void append(byte[] payload) {
    if (payload.length > 0 && !closedByUser) {
      readable.add(payload);
      readableBytes += payload.length;
    }
  }

  private void checkEof() {
    if (eofSeq >= 0 && ackNr == eofSeq) {
      eof = true;
    }
  }

  private void handleAck(UtpPacket packet, long now) {
    long ackedBytes = 0;
    boolean progress = false;
    int ack = packet.ackNr();
    for (Iterator<Outgoing> it = outgoing.values().iterator(); it.hasNext();) {
      Outgoing sent = it.next();
      boolean cumulative = ((ack - sent.seq) & 0xffff) < 0x8000;
      if (cumulative || packet.selectivelyAcked(sent.seq)) {
        it.remove();
        progress = true;
        if (sent.inFlight) {
          bytesInFlight -= sent.payload.length;
          packetsInFlight--;
        }
        ackedBytes += sent.payload.length;
        if (sent.transmissions == 1) {
          sampleRtt(now - sent.sentMicros);
        }
      }
    }
    if (progress) {
      timeouts = 0;
      duplicateAcks = 0;
      timeoutAtMicros = now + rtoMicros;
    } else if (packet.type() == UtpPacket.ST_STATE && ack == lastAckReceived && !outgoing.isEmpty()) {
      duplicateAcks++;
    }
    lastAckReceived = ack;
    if (ackedBytes > 0) {
      updateWindow(packet.timestampDiffMicros(), ackedBytes, now);
    }
    if (!outgoing.isEmpty()) {
      Outgoing oldest = outgoing.values().iterator().next();
      int laterAcked = 0;
      for (Outgoing sent : outgoing.values()) {
        if (packet.selectivelyAcked(sent.seq)) {
          laterAcked++;
        }
      }
      if (packet.selectiveAck() != null) {
        laterAcked = Math.max(laterAcked, countBits(packet.selectiveAck()));
      }
      if (!oldest.fastResent && oldest.inFlight
          && (duplicateAcks >= FAST_RETRANSMIT_THRESHOLD || laterAcked >= FAST_RETRANSMIT_THRESHOLD)) {
        oldest.fastResent = true;
        lossSeen(now);
        transmit(oldest, now);
      }
    }
  }

  private static int countBits(byte[] mask) {
    int n = 0;
    for (byte b : mask) {
      n += Integer.bitCount(b & 0xff);
    }
    return n;
  }

  // ---------------------------------------------------------------- RTT, RTO and LEDBAT

  void sampleRtt(long sample) {
    if (rttMicros == 0) {
      rttMicros = sample;
      rttVarMicros = sample / 2;
    } else {
      long delta = rttMicros - sample;
      rttVarMicros += (Math.abs(delta) - rttVarMicros) / 4;
      rttMicros += (sample - rttMicros) / 8;
    }
    rtoMicros = Math.min(MAX_RTO_MICROS, Math.max(MIN_RTO_MICROS, rttMicros + 4 * rttVarMicros));
  }

  void updateWindow(long timestampDiff, long ackedBytes, long now) {
    if (timestampDiff != 0) {
      updateBaseDelay(timestampDiff, now);
      long base = baseDelay();
      long delay = (timestampDiff - base) & 0xffffffffL;
      lastDelayMicros = delay > 0x7fffffffL ? 0 : delay;
    }
    long offTarget = TARGET_DELAY_MICROS - lastDelayMicros;
    if (slowStart && offTarget > 0) {
      maxWindow += ackedBytes;
      if (maxWindow >= slowStartThreshold) {
        slowStart = false;
      }
    } else {
      if (offTarget < 0) {
        slowStart = false;
      }
      double delayFactor = Math.max(-1.0, Math.min(1.0, (double) offTarget / TARGET_DELAY_MICROS));
      double windowFactor = (double) Math.min(ackedBytes, maxWindow) / Math.max(maxWindow, ackedBytes);
      maxWindow += (long) (MAX_WINDOW_GROWTH_PER_RTT * delayFactor * windowFactor);
    }
    maxWindow = Math.max(MIN_WINDOW, Math.min(MAX_WINDOW, maxWindow));
  }

  private void updateBaseDelay(long sample, long now) {
    if (now - baseDelayBucketStart >= BASE_DELAY_BUCKET_MICROS) {
      baseDelayPrevious = baseDelayCurrent;
      baseDelayCurrent = -1;
      baseDelayBucketStart = now;
    }
    if (baseDelayCurrent < 0 || (int) (sample - baseDelayCurrent) < 0) {
      baseDelayCurrent = sample;
    }
  }

  private long baseDelay() {
    if (baseDelayPrevious < 0 || (int) (baseDelayCurrent - baseDelayPrevious) < 0) {
      return baseDelayCurrent;
    }
    return baseDelayPrevious;
  }

  private void lossSeen(long now) {
    if (now - lastLossDecreaseMicros < Math.max(rttMicros, 1)) {
      return;
    }
    lastLossDecreaseMicros = now;
    maxWindow = Math.max(MIN_WINDOW, maxWindow / 2);
    slowStartThreshold = maxWindow;
    slowStart = false;
  }

  // ---------------------------------------------------------------- timers

  /** Retransmissions, keep-alive and the idle timeout. */
  void tick(long now) {
    if (state == State.SYN_SENT) {
      if (now >= timeoutAtMicros) {
        if (++synRetries > MAX_SYN_RETRIES) {
          fail(new java.net.SocketTimeoutException("No uTP answer from " + remote));
          return;
        }
        rtoMicros = Math.min(MAX_RTO_MICROS, rtoMicros * 2);
        transmit(outgoing.values().iterator().next(), now);
        timeoutAtMicros = now + rtoMicros;
      }
      return;
    }
    if (state != State.CONNECTED) {
      return;
    }
    // with data outstanding the retransmission limit decides; otherwise silence means the other side is gone
    if (outgoing.isEmpty() && now - lastReceiveMicros >= IDLE_TIMEOUT_MICROS) {
      fail(new java.net.SocketTimeoutException("The uTP connection to " + remote + " went silent"));
      return;
    }
    if (!outgoing.isEmpty() && now >= timeoutAtMicros) {
      if (++timeouts > MAX_TIMEOUTS) {
        fail(new java.net.SocketTimeoutException("The uTP connection to " + remote + " stopped answering"));
        return;
      }
      rtoMicros = Math.min(MAX_RTO_MICROS, rtoMicros * 2);
      slowStartThreshold = Math.max(MIN_WINDOW, maxWindow / 2);
      maxWindow = payloadLimit();
      slowStart = true;
      // everything in flight is presumed lost: resend from the oldest as the window allows
      for (Outgoing sent : outgoing.values()) {
        sent.inFlight = false;
        sent.fastResent = false;
      }
      bytesInFlight = 0;
      packetsInFlight = 0;
      transmit(outgoing.values().iterator().next(), now);
      timeoutAtMicros = now + rtoMicros;
      pump(now);
    } else if (outgoing.isEmpty() && now - lastSendMicros >= KEEPALIVE_MICROS) {
      sendAck(now);
    }
  }

  /** Whether the connection is done and can be forgotten. */
  boolean finished() {
    return state == State.FAILED || state == State.CLOSED
        || closedByUser && finSent && outgoing.isEmpty() && (eof || readable.isEmpty());
  }

  void fail(IOException why) {
    if (state == State.FAILED || state == State.CLOSED) {
      return;
    }
    failure = state == State.SYN_SENT && why instanceof SocketException
        ? new ConnectException("uTP connection to " + remote + " refused") : why;
    state = State.FAILED;
    changed.signalAll();
  }

  /** The window the reader opened again after it was nearly full: tell the sender. */
  void afterRead(long now) {
    if (windowWasClosed && advertisedWindow() >= 2L * payloadLimit() && state == State.CONNECTED) {
      sendAck(now);
    }
  }

}
