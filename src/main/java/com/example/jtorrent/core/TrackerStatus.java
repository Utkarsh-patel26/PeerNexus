package com.example.jtorrent.core;

/**
 * What is known about one tracker of a torrent.
 *
 * @param url announce URL
 * @param state whether it was contacted and how the last announce went
 * @param seeders complete peers it reported on the last good announce
 * @param leechers incomplete peers it reported on the last good announce
 * @param peers peers it returned on the last good announce
 * @param lastAnnounceMs clock time of the last attempt, -1 if never
 * @param announces announces attempted so far
 * @param message the tracker's failure reason or the error that stopped the announce, empty if none
 */
public record TrackerStatus(String url, State state, int seeders, int leechers, int peers, long lastAnnounceMs,
        int announces, String message) {

    /** How the last announce to a tracker went. */
    public enum State {
        NOT_CONTACTED, OK, FAILED
    }

    /**
     * A tracker nothing has been sent to yet.
     *
     * @param url announce URL
     * @return status
     */
    public static TrackerStatus notContacted(String url) {
        return new TrackerStatus(url, State.NOT_CONTACTED, 0, 0, 0, -1, 0, "");
    }
}
