package com.example.jtorrent.streaming;

import java.util.Locale;
import java.util.Map;

/** Content types for the media and document files people stream. */
final class MimeTypes {

    private static final String DEFAULT = "application/octet-stream";
    private static final Map<String, String> BY_EXTENSION = Map.ofEntries(
            Map.entry("mp4", "video/mp4"), Map.entry("m4v", "video/mp4"), Map.entry("mkv", "video/x-matroska"),
            Map.entry("webm", "video/webm"), Map.entry("avi", "video/x-msvideo"), Map.entry("mov", "video/quicktime"),
            Map.entry("ogv", "video/ogg"), Map.entry("mpg", "video/mpeg"), Map.entry("mpeg", "video/mpeg"),
            Map.entry("ts", "video/mp2t"), Map.entry("mp3", "audio/mpeg"), Map.entry("flac", "audio/flac"),
            Map.entry("ogg", "audio/ogg"), Map.entry("opus", "audio/opus"), Map.entry("wav", "audio/wav"),
            Map.entry("m4a", "audio/mp4"), Map.entry("aac", "audio/aac"), Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"), Map.entry("png", "image/png"), Map.entry("gif", "image/gif"),
            Map.entry("vtt", "text/vtt"), Map.entry("srt", "application/x-subrip"), Map.entry("txt", "text/plain"),
            Map.entry("pdf", "application/pdf"));

    private MimeTypes() {
    }

    /**
     * Content type for a file name, by extension.
     *
     * @param name file name, may be null
     * @return a media type, {@code application/octet-stream} when unknown
     */
    static String forFileName(String name) {
        if (name == null) {
            return DEFAULT;
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return DEFAULT;
        }
        return BY_EXTENSION.getOrDefault(name.substring(dot + 1).toLowerCase(Locale.ROOT), DEFAULT);
    }
}
