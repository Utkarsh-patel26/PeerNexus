package com.example.jtorrent.metadata;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.parser.TorrentFile;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Creates .torrent files from files or directories.
 * Supports single-file and multi-file torrents with configurable piece sizes.
 */
public class TorrentCreator {
    private static final int MIN_PIECE_SIZE = PieceSizes.MIN;
    private static final int MAX_PIECE_SIZE = PieceSizes.MAX;
    private static final int READ_CHUNK = 64 * 1024;
    private static final long REPORT_EVERY = 1024 * 1024;

    private final List<String> trackers;
    private final String comment;
    private final String createdBy;
    private final boolean privateTorrent;
    private final int pieceSize;
    private final java.util.function.BooleanSupplier cancelled;
    private final AttributeReader attributes;
    private final List<String> warnings = new ArrayList<>();

    /**
     * Progress callback interface for torrent creation.
     */
    public interface ProgressCallback {
        void onProgress(long current, long total, String status);
    }

    /** Reads the attributes of a path without following a symbolic link. */
    @FunctionalInterface
    public interface AttributeReader {
        java.nio.file.attribute.BasicFileAttributes read(Path path) throws IOException;
    }

    /** Thrown when the caller asked to stop. Nothing has been written. */
    public static class CancelledException extends IOException {
        private static final long serialVersionUID = 1L;

        public CancelledException() {
            super("Torrent creation was cancelled");
        }
    }

    /**
     * Things the creator left out or could not keep, in plain words (symbolic links, empty folders).
     *
     * @return the warnings of the last torrent created
     */
    public synchronized List<String> warnings() {
        return List.copyOf(warnings);
    }

    /**
     * Builder for TorrentCreator configuration.
     */
    public static class Builder {
        private final List<String> trackers = new ArrayList<>();
        private String comment = "";
        private String createdBy = "JTorrent 1.0";
        private boolean privateTorrent = false;
        private int pieceSize = 0; // 0 = auto-calculate
        private java.util.function.BooleanSupplier cancelled = () -> false;
        private AttributeReader attributes = path -> Files.readAttributes(path,
                java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);

        public Builder addTracker(String trackerUrl) {
            trackers.add(trackerUrl);
            return this;
        }

        public Builder addTrackers(List<String> trackerUrls) {
            trackers.addAll(trackerUrls);
            return this;
        }

        public Builder setComment(String comment) {
            this.comment = comment;
            return this;
        }

        public Builder setCreatedBy(String createdBy) {
            this.createdBy = createdBy;
            return this;
        }

        public Builder setPrivate(boolean privateTorrent) {
            this.privateTorrent = privateTorrent;
            return this;
        }

        /**
         * Let the caller stop the hashing: it is asked before every chunk that is read.
         *
         * @param cancelled true once the work should stop
         * @return this builder
         */
        public Builder setCancellation(java.util.function.BooleanSupplier cancelled) {
            this.cancelled = cancelled;
            return this;
        }

        /**
         * How file attributes are read without following links (a test can inject links on any OS).
         *
         * @param reader reads the attributes of a path without following a symbolic link
         * @return this builder
         */
        public Builder setAttributeReader(AttributeReader reader) {
            this.attributes = reader;
            return this;
        }

        public Builder setPieceSize(int pieceSize) {
            if (pieceSize != 0 && (pieceSize < MIN_PIECE_SIZE || pieceSize > MAX_PIECE_SIZE)) {
                throw new IllegalArgumentException(
                        "Piece size must be between " + MIN_PIECE_SIZE + " and " + MAX_PIECE_SIZE);
            }
            if (pieceSize != 0 && (pieceSize & (pieceSize - 1)) != 0) {
                throw new IllegalArgumentException("Piece size must be a power of 2");
            }
            this.pieceSize = pieceSize;
            return this;
        }

        public TorrentCreator build() {
            return new TorrentCreator(trackers, comment, createdBy, privateTorrent, pieceSize, cancelled, attributes);
        }
    }

    private TorrentCreator(List<String> trackers, String comment, String createdBy,
            boolean privateTorrent, int pieceSize, java.util.function.BooleanSupplier cancelled,
            AttributeReader attributes) {
        this.cancelled = cancelled;
        this.attributes = attributes;
        this.trackers = new ArrayList<>(trackers);
        this.comment = comment;
        this.createdBy = createdBy;
        this.privateTorrent = privateTorrent;
        this.pieceSize = pieceSize;
    }

    /** One regular file of the payload, as it was when the folder was scanned. */
    private record Source(Path path, List<String> components, long length) {
    }

    /**
     * Create a torrent file from a file or directory. The data is read once, in small chunks (memory does not grow with
     * the size), nothing is written until the end, and a file that changes while it is read fails the creation.
     *
     * @param inputPath  Path to file or directory
     * @param outputPath Path for the .torrent file
     * @param callback   Optional progress callback
     * @throws CancelledException if the cancellation supplier said stop
     * @throws IOException if file operations fail
     */
    public void createTorrent(Path inputPath, Path outputPath, ProgressCallback callback)
            throws IOException {
        synchronized (this) {
            warnings.clear();
        }
        if (!Files.exists(inputPath)) {
            throw new IOException("Input path does not exist: " + inputPath);
        }

        boolean directory = Files.isDirectory(inputPath);
        List<Source> sources = directory ? scan(inputPath) : List.of(single(inputPath));
        long totalSize = 0;
        for (Source source : sources) {
            totalSize += source.length();
        }
        int size = pieceSize == 0 ? PieceSizes.forTotalLength(totalSize) : pieceSize;

        Map<String, Object> info = new HashMap<>();
        info.put("piece length", (long) size);
        info.put("name", inputPath.getFileName().toString());
        if (directory) {
            List<Map<String, Object>> filesList = new ArrayList<>();
            for (Source source : sources) {
                Map<String, Object> fileInfo = new HashMap<>();
                fileInfo.put("length", source.length());
                fileInfo.put("path", source.components());
                filesList.add(fileInfo);
            }
            info.put("files", filesList);
        } else {
            info.put("length", totalSize);
        }
        info.put("pieces", hashPieces(sources, size, totalSize, callback));

        if (privateTorrent) {
            info.put("private", 1L);
        }

        // Build main torrent dictionary
        Map<String, Object> torrent = new HashMap<>();
        if (!trackers.isEmpty()) {
            if (trackers.size() == 1) {
                torrent.put("announce", trackers.get(0));
            } else {
                // Multi-tracker support (BEP-12)
                torrent.put("announce", trackers.get(0));
                List<List<String>> announceList = new ArrayList<>();
                for (String tracker : trackers) {
                    announceList.add(Arrays.asList(tracker));
                }
                torrent.put("announce-list", announceList);
            }
        }

        if (!comment.isEmpty()) {
            torrent.put("comment", comment);
        }
        if (!createdBy.isEmpty()) {
            torrent.put("created by", createdBy);
        }
        torrent.put("creation date", System.currentTimeMillis() / 1000);
        torrent.put("info", info);

        // Write to file
        try {
            byte[] encodedTorrent = BencodeParser.encode(torrent);
            try (FileOutputStream fos = new FileOutputStream(outputPath.toFile())) {
                fos.write(encodedTorrent);
            }
        } catch (BencodeException e) {
            throw new IOException("Failed to encode torrent", e);
        }

        if (callback != null) {
            callback.onProgress(totalSize, totalSize, "Torrent created successfully");
        }
    }

    private Source single(Path file) throws IOException {
        java.nio.file.attribute.BasicFileAttributes attrs = attributes.read(file);
        if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
            throw new IOException(file + " is a symbolic link or not a regular file; share the file it points to");
        }
        return new Source(file, List.of(file.getFileName().toString()), attrs.size());
    }

    private void warn(String message) {
        synchronized (this) {
            warnings.add(message);
        }
    }

    /** The regular files under a folder, sorted; links are skipped, empty folders are reported. */
    private List<Source> scan(Path root) throws IOException {
        List<Source> found = new ArrayList<>();
        List<Path> folders = new ArrayList<>();
        Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                if (!dir.equals(root) && attributes.read(dir).isSymbolicLink()) {
                    warn("Skipped " + root.relativize(dir) + ": it is a symbolic link");
                    return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                }
                if (!dir.equals(root)) {
                    folders.add(dir);
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs)
                    throws IOException {
                java.nio.file.attribute.BasicFileAttributes own = attributes.read(file);
                if (own.isSymbolicLink()) {
                    warn("Skipped " + root.relativize(file) + ": it is a symbolic link");
                } else if (own.isRegularFile()) {
                    Path relative = root.relativize(file);
                    List<String> components = new ArrayList<>();
                    for (int i = 0; i < relative.getNameCount(); i++) {
                        components.add(relative.getName(i).toString());
                    }
                    found.add(new Source(file, components, own.size()));
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        found.sort(java.util.Comparator.comparing(source -> source.path().toFile()));
        for (Path folder : folders) {
            boolean used = false;
            for (Source source : found) {
                if (source.path().startsWith(folder)) {
                    used = true;
                    break;
                }
            }
            if (!used) {
                warn("Left out " + root.relativize(folder) + ": an empty folder cannot be stored in a torrent");
            }
        }
        return found;
    }

    private byte[] hashPieces(List<Source> sources, int size, long totalSize, ProgressCallback callback)
            throws IOException {
        MessageDigest sha1;
        try {
            // SHA-1 piece hashes are what BEP 3 defines for a .torrent file. See SECURITY.md.
            sha1 = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-1 algorithm not available", e);
        }
        java.io.ByteArrayOutputStream hashes = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[READ_CHUNK];
        long inPiece = 0;
        long processed = 0;
        long nextReport = REPORT_EVERY;

        for (Source source : sources) {
            long read = 0;
            try (FileInputStream in = new FileInputStream(source.path().toFile())) {
                int n;
                while ((n = in.read(chunk)) != -1) {
                    if (cancelled.getAsBoolean()) {
                        throw new CancelledException();
                    }
                    read += n;
                    if (read > source.length()) {
                        throw changed(source);
                    }
                    int offset = 0;
                    boolean pieceDone = false;
                    while (offset < n) {
                        int take = (int) Math.min(n - offset, size - inPiece);
                        sha1.update(chunk, offset, take);
                        inPiece += take;
                        offset += take;
                        processed += take;
                        if (inPiece == size) {
                            hashes.write(sha1.digest());
                            inPiece = 0;
                            pieceDone = true;
                        }
                    }
                    if (callback != null && (pieceDone || processed >= nextReport)) {
                        callback.onProgress(processed, totalSize, "Hashing");
                        nextReport = processed + REPORT_EVERY;
                    }
                }
            }
            if (read != source.length()) {
                throw changed(source);
            }
        }
        if (inPiece > 0) {
            hashes.write(sha1.digest());
        }
        return hashes.toByteArray();
    }

    private static IOException changed(Source source) {
        return new IOException("The file changed while it was being hashed: " + source.path());
    }

    /**
     * Calculate the info hash for verification (before file creation).
     */
    public static byte[] calculateInfoHash(Path torrentFile) throws IOException {
        try {
            TorrentFile parsed = TorrentFile.parse(torrentFile.toFile());
            return parsed.infoHash();
        } catch (BencodeException e) {
            throw new IOException("Failed to parse torrent file", e);
        }
    }
}
