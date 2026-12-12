package com.example.jtorrent.peer;

/** Answers BEP 9 metadata requests from the raw info dictionary of a torrent we have. */
public final class MetadataServer {

  /** Requests answered per peer connection; a real fetch needs one per 16 KiB of metadata. */
  public static final int MAX_REQUESTS_PER_PEER = 512;

  private final byte[] info;

  public MetadataServer(byte[] info) {
    this.info = info.clone();
  }

  public int size() {
    return info.length;
  }

  /**
   * Answer one message from a peer.
   *
   * @param request the peer's message
   * @param requestsSoFar how many requests this peer has already made on this connection
   * @return DATA for a valid request, REJECT for anything else that is a request, or null for a message that needs no
   *     answer (a peer's own DATA or REJECT)
   */
  public MetadataMessage answer(MetadataMessage request, int requestsSoFar) {
    if (request.getMsgType() != MetadataMessage.REQUEST) {
      return null;
    }
    int piece = request.getPiece();
    long start = (long) piece * MetadataMessage.PIECE_SIZE;
    if (requestsSoFar >= MAX_REQUESTS_PER_PEER || piece < 0 || start >= info.length) {
      return MetadataMessage.createReject(piece);
    }
    int end = (int) Math.min(info.length, start + MetadataMessage.PIECE_SIZE);
    return MetadataMessage.createData(piece, info.length, java.util.Arrays.copyOfRange(info, (int) start, end));
  }
}
