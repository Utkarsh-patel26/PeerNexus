package com.example.jtorrent.events;

import java.util.Map;

/** Something happened in a watch-party room; the WebSocket passes it on as {@code {"type":"room", ...}}. */
public class RoomActivityEvent extends TorrentEvent {

    private final Map<String, Object> message;

    /**
     * Create the event.
     *
     * @param message what to tell clients: the room id, the kind of event and its details
     */
    public RoomActivityEvent(Map<String, Object> message) {
        super();
        this.message = Map.copyOf(message);
    }

    @Override
    public byte[] getInfoHash() {
        return null; // Global event
    }

    /**
     * What to tell clients.
     *
     * @return the room id, the kind of event and its details
     */
    public Map<String, Object> getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return "RoomActivity" + message;
    }
}
