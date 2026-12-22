package com.example.jtorrent.web;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.scheduler.BandwidthLimiter;
import com.example.jtorrent.util.JsonException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code GET|PUT /api/settings/limits}: the global speed limits, read from and applied to the live limiter. */
public class SettingsController {

    private static final String UPLOAD = "maxUploadKBps";
    private static final String DOWNLOAD = "maxDownloadKBps";

    private final TorrentSessionManager manager;
    private final Config config;
    private final ConfigStore store;

    /**
     * Create the controller.
     *
     * @param manager the session manager that owns the limiter
     * @param store where changed settings are saved
     */
    public SettingsController(TorrentSessionManager manager, ConfigStore store) {
        this.manager = manager;
        this.config = manager.getConfig();
        this.store = store;
    }

    private Map<String, Object> limits() {
        BandwidthLimiter limiter = manager.getBandwidthLimiter();
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put(UPLOAD, limiter.getGlobalUploadLimit() / 1024);
        limits.put(DOWNLOAD, limiter.getGlobalDownloadLimit() / 1024);
        return limits;
    }

    public String getLimits() {
        synchronized (store) {
            return JsonResponse.success(limits());
        }
    }

    /**
     * Change one or both limits.
     *
     * @param body JSON object with {@code maxUploadKBps} and/or {@code maxDownloadKBps} (0 = unlimited)
     * @return JSON response with the limits now in force, or the reason the request was refused
     */
    public String putLimits(String body) {
        synchronized (store) {
            return updateLimits(body);
        }
    }

    private String updateLimits(String body) {
        Map<String, Object> request;
        try {
            request = JsonResponse.parse(body);
        } catch (JsonException e) {
            return JsonResponse.error(e.getMessage());
        }
        if (request.isEmpty()) {
            return JsonResponse.error("No settings given; send " + UPLOAD + " and/or " + DOWNLOAD);
        }
        for (String key : request.keySet()) {
            if (!key.equals(UPLOAD) && !key.equals(DOWNLOAD)) {
                return JsonResponse.error("Unknown setting \"" + key + "\"");
            }
        }
        long upload = manager.getBandwidthLimiter().getGlobalUploadLimit();
        long download = manager.getBandwidthLimiter().getGlobalDownloadLimit();
        for (Map.Entry<String, Object> entry : request.entrySet()) {
            if (!(entry.getValue() instanceof Long kb) || kb < 0 || kb > Long.MAX_VALUE / 1024) {
                return JsonResponse.error("\"" + entry.getKey() + "\" must be a whole number of at least 0");
            }
            if (entry.getKey().equals(UPLOAD)) {
                upload = kb * 1024;
            } else {
                download = kb * 1024;
            }
        }
        Config updated = config.copy();
        updated.setMaxUploadBytesPerSec(upload);
        updated.setMaxDownloadBytesPerSec(download);
        try {
            store.save(updated);
        } catch (IOException e) {
            return JsonResponse.error("Could not save limits: " + e.getMessage());
        }
        manager.setSpeedLimits(upload, download);
        return JsonResponse.success(limits());
    }

    private Map<String, Object> queueSettings() {
        Map<String, Object> queue = new LinkedHashMap<>();
        queue.put("maxActiveDownloads", config.getMaxActiveDownloads());
        queue.put("maxActiveSeeds", config.getMaxActiveSeeds());
        queue.put("maxActiveTorrents", config.getMaxActiveTorrents());
        return queue;
    }

    public String getQueue() {
        synchronized (store) {
            return JsonResponse.success(queueSettings());
        }
    }

    /**
     * Change the active torrent limits (0 = unlimited) and apply them to the queue now.
     *
     * @param body JSON object with any of {@code maxActiveDownloads}, {@code maxActiveSeeds}, {@code maxActiveTorrents}
     * @return JSON response with the limits now in force, or the reason the request was refused
     */
    public String putQueue(String body) {
        synchronized (store) {
            return updateQueue(body);
        }
    }

    private String updateQueue(String body) {
        Map<String, Object> request;
        try {
            request = JsonResponse.parse(body);
        } catch (JsonException e) {
            return JsonResponse.error(e.getMessage());
        }
        if (request.isEmpty()) {
            return JsonResponse.error("No settings given; send maxActiveDownloads, maxActiveSeeds and/or maxActiveTorrents");
        }
        for (Map.Entry<String, Object> entry : request.entrySet()) {
            if (!queueSettings().containsKey(entry.getKey())) {
                return JsonResponse.error("Unknown setting \"" + entry.getKey() + "\"");
            }
            if (!(entry.getValue() instanceof Long number) || number < 0 || number > 1000) {
                return JsonResponse.error("\"" + entry.getKey() + "\" must be a whole number from 0 to 1000");
            }
        }
        Config updated = config.copy();
        for (Map.Entry<String, Object> entry : request.entrySet()) {
            int value = ((Long) entry.getValue()).intValue();
            switch (entry.getKey()) {
                case "maxActiveDownloads" -> updated.setMaxActiveDownloads(value);
                case "maxActiveSeeds" -> updated.setMaxActiveSeeds(value);
                default -> updated.setMaxActiveTorrents(value);
            }
        }
        try {
            store.save(updated);
        } catch (IOException e) {
            return JsonResponse.error("Could not save queue limits: " + e.getMessage());
        }
        config.setMaxActiveDownloads(updated.getMaxActiveDownloads());
        config.setMaxActiveSeeds(updated.getMaxActiveSeeds());
        config.setMaxActiveTorrents(updated.getMaxActiveTorrents());
        manager.applyQueueLimits();
        return JsonResponse.success(queueSettings());
    }
}
