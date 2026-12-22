package com.example.jtorrent.web;

import com.example.jtorrent.core.ActivePeer;
import com.example.jtorrent.core.TorrentSessionManager;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class PeerController {

    private final TorrentSessionManager sessionManager;

    public PeerController(TorrentSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    public String getPeers(String hash) {
        try {
            var session = sessionManager.getSession(hash);
            if (session == null) {
                return JsonResponse.error("Torrent not found");
            }
            return peersOf(session, hash);
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    /**
     * The peers of one session, as the REST API shows them.
     *
     * @param session the session
     * @return JSON envelope with the peers
     */
    public String peersOf(com.example.jtorrent.core.TorrentSession session) {
        return peersOf(session, session.getTorrentFile().infoHashHex());
    }

    private String peersOf(com.example.jtorrent.core.TorrentSession session, String hash) {
        try {
            List<ActivePeer> peers = session.getActivePeersSnapshot();
            List<Map<String, Object>> peerList = peers.stream()
                    .map(this::toJson)
                    .collect(Collectors.toList());

            return JsonResponse.success(Map.of(
                    "hash", hash,
                    "count", peerList.size(),
                    "peers", peerList));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    private Map<String, Object> toJson(ActivePeer peer) {
        var conn = peer.getConnection();
        var stats = peer.getStats();
        var endpoint = peer.getAddress();
        var result = new java.util.LinkedHashMap<String, Object>();
        if (endpoint.getAddress() != null) {
            String ip = endpoint.getAddress().getHostAddress();
            result.put("ip", ip);
            result.put("port", endpoint.getPort());
            result.put("address", (ip.contains(":") ? "[" + ip + "]" : ip) + ":" + endpoint.getPort());
        } else {
            result.put("address", endpoint.toString());
        }
        result.put("client", parseClientName(conn.remotePeerId()));
        result.put("downloadRate", peer.getDownloadRate());
        result.put("uploadRate", stats != null ? stats.getUploadRateBytesPerSec() : 0.0);
        result.put("downloaded", stats != null ? stats.getTotalDownloaded() : 0L);
        result.put("uploaded", stats != null ? stats.getTotalUploaded() : 0L);
        result.put("isSeeder", conn.isPeerSeeder());
        result.put("isChoking", conn.peerChoking());
        result.put("isInterested", conn.peerInterested());
        result.put("via", conn.pathKind().label());
        return result;
    }

    private String parseClientName(byte[] peerId) {
        if (peerId == null || peerId.length < 8) {
            return "Unknown";
        }
        if (peerId[0] == '-' && peerId[7] == '-') {
            return new String(peerId, 1, 2) + " " +
                    String.format("%c.%c.%c.%c", peerId[3], peerId[4], peerId[5], peerId[6]);
        }
        return "Unknown";
    }
}
