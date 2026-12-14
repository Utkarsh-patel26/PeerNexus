package com.example.jtorrent.web;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class TorrentController {

    private final TorrentSessionManager sessionManager;

    public TorrentController(TorrentSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    public String list() {
        List<Map<String, Object>> torrents = sessionManager.getAllSessions().stream()
                .map(this::toJson)
                .collect(Collectors.toList());
        return JsonResponse.success(torrents);
    }

    public String add(String body) {
        try {
            Map<String, Object> request = JsonResponse.parse(body);
            String input = (String) request.get("input");
            String link = (String) request.get("link");
            String outputDir = (String) request.getOrDefault("outputDir", "./downloads");

            if (link != null && !link.isEmpty()) {
                com.example.jtorrent.share.ShareReceiver receiver =
                        new com.example.jtorrent.share.ShareReceiver(sessionManager);
                String received = receiver.add(link, java.nio.file.Path.of(outputDir),
                        Boolean.TRUE.equals(request.get("chooseFiles")));
                sessionManager.startTorrent(received);
                return JsonResponse.success(Map.of("hash", received, "status", "added"));
            }

            if (input == null || input.isEmpty()) {
                return JsonResponse.error("Missing input parameter");
            }

            String hash = sessionManager.addTorrent(input, outputDir);
            return JsonResponse.success(Map.of("hash", hash, "status", "added"));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    public String remove(String hash) {
        try {
            sessionManager.removeTorrent(hash);
            return JsonResponse.success(Map.of("hash", hash, "status", "removed"));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    public String start(String hash) {
        try {
            sessionManager.startTorrent(hash);
            return JsonResponse.success(Map.of("hash", hash, "status", "started"));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    /**
     * Move a torrent in the queue.
     *
     * @param hash info hash
     * @param body JSON with {@code move}: top, up, down or bottom
     * @return JSON response with the new order
     */
    public String move(String hash, String body) {
        try {
            Object move = JsonResponse.parse(body).get("move");
            if (!(move instanceof String text)) {
                return JsonResponse.error("Send {\"move\": \"top\"|\"up\"|\"down\"|\"bottom\"}");
            }
            sessionManager.moveInQueue(hash, text);
            return JsonResponse.success(Map.of("hash", hash, "queue", sessionManager.queueOrder()));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    public String stop(String hash) {
        try {
            sessionManager.stopTorrent(hash);
            return JsonResponse.success(Map.of("hash", hash, "status", "stopped"));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    private Map<String, Object> toJson(TorrentSession session) {
        // A torrent waiting in the queue has not loaded its metadata yet
        String hash = sessionManager.hashOf(session);
        var downloadState = session.getDownloadState();
        var torrentFile = session.getTorrentFile();
        long totalSize = torrentFile == null ? 0 : torrentFile.totalLength();
        long downloaded = downloadState == null ? 0 : downloadState.getDownloadedBytes();
        double progress = totalSize > 0 ? (double) downloaded / totalSize : 0.0;
        String state = sessionManager.isQueued(hash) ? "QUEUED"
                : session.isAwaitingFileSelection() ? "AWAITING_FILES"
                : session.isComplete() ? "COMPLETED" : (session.isRunning() ? "DOWNLOADING" : "STOPPED");

        Map<String, Object> json = new java.util.LinkedHashMap<>(Map.of(
                "hash", hash,
                "name", session.getName() == null ? hash : session.getName(),
                "size", totalSize,
                "downloaded", downloaded,
                "uploaded", session.getTotalUploadedBytes(),
                "downloadRate", session.getDownloadRateBytesPerSec(),
                "uploadRate", session.getUploadRateBytesPerSec(),
                "progress", progress,
                "state", state,
                "peers", session.getConnectedPeerCount()));
        json.put("queuePosition", sessionManager.queueOrder().indexOf(hash) + 1);
        return json;
    }
}
