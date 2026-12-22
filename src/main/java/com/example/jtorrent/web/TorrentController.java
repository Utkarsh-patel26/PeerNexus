package com.example.jtorrent.web;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import java.util.List;
import java.util.Map;

public class TorrentController {

    private final TorrentSessionManager sessionManager;

    public TorrentController(TorrentSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    public String list() {
        List<String> order = sessionManager.queueOrder();
        Map<String, Integer> positions = java.util.HashMap.newHashMap(order.size());
        for (int i = 0; i < order.size(); i++) {
            positions.put(order.get(i), i + 1);
        }
        List<Map<String, Object>> torrents = new java.util.ArrayList<>(order.size());
        for (TorrentSession session : sessionManager.getAllSessions()) {
            String hash = sessionManager.hashOf(session);
            if (hash != null) {
                // A session removed during iteration must not invalidate the rest of the response.
                torrents.add(toJson(session, hash, positions.getOrDefault(hash, 0)));
            }
        }
        return JsonResponse.success(torrents);
    }

    public synchronized String add(String body) {
        try {
            Map<String, Object> request = JsonResponse.parse(body);
            String input = (String) request.get("input");
            String link = (String) request.get("link");
            String outputDir = (String) request.get("outputDir");
            if (outputDir == null || outputDir.isBlank()) {
                outputDir = sessionManager.getConfig().getDownloadDirectory();
            }

            if (link != null && !link.isEmpty()) {
                com.example.jtorrent.share.ShareReceiver receiver =
                        new com.example.jtorrent.share.ShareReceiver(sessionManager);
                String received = receiver.add(link, java.nio.file.Path.of(outputDir),
                        Boolean.TRUE.equals(request.get("chooseFiles")));
                sessionManager.startTorrent(received);
                return JsonResponse.success(Map.of("hash", received, "status", "added"));
            }

            if (request.get("torrentBase64") instanceof String encoded && !encoded.isEmpty()) {
                input = saveUpload(encoded);
            }

            if (input == null || input.isEmpty()) {
                return JsonResponse.error("Missing input parameter");
            }

            if (Boolean.TRUE.equals(request.get("chooseFiles"))) {
                // wait for the choice of files: the torrent starts, and holds once the list of files is known
                String held = sessionManager.addTorrent(input, outputDir, session -> session.holdForFileSelection(true));
                boolean magnet = input.startsWith("magnet:");
                sessionManager.remember(held, new com.example.jtorrent.persistence.DownloadList.Entry(
                        magnet ? "magnet" : "file",
                        magnet ? input : java.nio.file.Path.of(input).toAbsolutePath().toString(),
                        java.nio.file.Path.of(outputDir).toAbsolutePath().toString(), false, true));
                sessionManager.startTorrent(held);
                return JsonResponse.success(Map.of("hash", held, "status", "added"));
            }
            String hash = sessionManager.addTorrent(input, outputDir);
            return JsonResponse.success(Map.of("hash", hash, "status", "added"));
        } catch (Exception e) {
            return JsonResponse.error(e.getMessage());
        }
    }

    /** The largest .torrent file taken from a browser: a real one is a few hundred kilobytes at most. */
    private static final int MAX_UPLOAD_BYTES = 4 * 1024 * 1024;

    /**
     * Keep a .torrent file sent by the browser in the state directory, so the torrent is added from a file that is
     * still there after a restart.
     *
     * @param encoded the file in base64
     * @return the path of the saved file
     * @throws Exception when the text is not base64, the file is too large or it is not a torrent
     */
    private String saveUpload(String encoded) throws Exception {
        if (encoded.length() > MAX_UPLOAD_BYTES * 4L / 3 + 8) {
            throw new IllegalArgumentException("The .torrent file is too large (the limit is 4 MB)");
        }
        byte[] bytes;
        try {
            bytes = java.util.Base64.getDecoder().decode(encoded.replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The .torrent file must be sent as base64 text");
        }
        if (bytes.length > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("The .torrent file is too large (the limit is 4 MB)");
        }
        com.example.jtorrent.parser.TorrentFile torrent = com.example.jtorrent.parser.TorrentFile.parse(bytes);
        if (sessionManager.getSession(torrent.infoHashHex()) != null) {
            throw new IllegalArgumentException("This torrent is already in your downloads.");
        }
        java.nio.file.Path folder = java.nio.file.Path.of(sessionManager.getConfig().getStateDirectory(), "uploads");
        java.nio.file.Files.createDirectories(folder);
        java.nio.file.Path file = folder.resolve(torrent.infoHashHex() + ".torrent");
        java.nio.file.Files.write(file, bytes);
        return file.toString();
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

    private Map<String, Object> toJson(TorrentSession session, String hash, int queuePosition) {
        var downloadState = session.getDownloadState();
        var torrentFile = session.getTorrentFile();
        long totalSize = torrentFile == null ? 0 : torrentFile.totalLength();
        long downloaded = downloadState == null ? 0 : downloadState.getDownloadedBytes();
        double progress = totalSize > 0 ? (double) downloaded / totalSize : 0.0;
        String error = session.isRunning() ? null : session.getSessionError();
        String state = error != null ? "ERROR"
                : sessionManager.isQueued(hash) ? "QUEUED"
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
        json.put("queuePosition", queuePosition);
        String status = session.getMetadataStatus();
        if (status != null) {
            json.put("metadataStatus", status);
        }
        if (error != null) {
            json.put("error", error);
        }
        return json;
    }
}
