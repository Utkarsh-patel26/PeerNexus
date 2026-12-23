package com.example.jtorrent.streaming;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.share.PrivateCipher;
import com.example.jtorrent.share.PrivateRangeReader;
import com.example.jtorrent.share.PrivateShareFiles;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;

/**
 * Serves bytes of files that are still downloading: each read waits only for the pieces it needs, asks the downloader to
 * fetch them first, and returns the real bytes from disk.
 */
public final class StreamingManager {

    private static final Logger logger = Logger.getLogger(StreamingManager.class);

    /** Pieces after the ones being read that are fetched next, so playback does not stall at every piece boundary. */
    static final int LOOKAHEAD_PIECES = 8;
    private static final long DEFAULT_READ_TIMEOUT_MILLIS = 60_000;

    private final ConcurrentHashMap<String, StreamingSession> sessions = new ConcurrentHashMap<>();
    private final HttpStreamServer streamServer;
    private static final long RECOVERY_GRACE_MILLIS = 180_000;
    private volatile Long readTimeoutMillis;

    public StreamingManager(int port) {
        this.streamServer = new HttpStreamServer(port, this);
    }

    public void start() throws Exception {
        streamServer.start();
        logger.info("Streaming manager started");
    }

    public void stop() {
        streamServer.stop();
        sessions.values().forEach(StreamingSession::stop);
        sessions.clear();
        logger.info("Streaming manager stopped");
    }

    /**
     * The port the HTTP stream server listens on (useful when it was started on port 0).
     *
     * @return port, or -1 if not started
     */
    public int getPort() {
        return streamServer.getPort();
    }

    /**
     * How long a read waits for the pieces it needs before giving up.
     *
     * @param millis timeout in milliseconds
     */
    public void setReadTimeoutMillis(long millis) {
        this.readTimeoutMillis = millis;
    }

    private static String key(String hash, int fileIndex) {
        return hash.toLowerCase(Locale.ROOT) + ":" + fileIndex;
    }

    /**
     * Start (or reuse) streaming of one file of a running session.
     *
     * @param torrentSession a session whose metadata is loaded
     * @param fileIndex index of the file in the torrent
     * @return the streaming session
     */
    public StreamingSession startStreaming(TorrentSession torrentSession, int fileIndex) {
        TorrentFile torrentFile = torrentSession.getTorrentFile();
        if (torrentFile == null) {
            throw new IllegalStateException("Torrent metadata not loaded yet");
        }
        byte[] shareKey = torrentSession.shareKey();
        if (shareKey != null) {
            // a private share: the torrent holds only encrypted files, and the caller means the files inside
            return startPrivateStreaming(torrentFile.infoHashHex(), torrentSession.asStreamSource(), shareKey,
                    fileIndex);
        }
        return startStreaming(torrentFile.infoHashHex(), torrentSession.asStreamSource(), fileIndex);
    }

    /**
     * Start (or reuse) streaming of one file from a source.
     *
     * @param hash info hash (hex) used to look the stream up
     * @param source the download to read from
     * @param fileIndex index of the file in the torrent
     * @return the streaming session
     */
    public StreamingSession startStreaming(String hash, StreamSource source, int fileIndex) {
        return sessions.computeIfAbsent(key(hash, fileIndex), k -> {
            StreamingSession session = new StreamingSession(source, fileIndex, this);
            logger.info("Started streaming session: %s file %d", hash, fileIndex);
            return session;
        });
    }

    /**
     * Start (or reuse) streaming of one file of a private share, from its encrypted form.
     *
     * @param hash info hash (hex) used to look the stream up
     * @param source the download of the encrypted share
     * @param shareKey the key from the link
     * @param fileNumber the file's place in the torrent (and number in the share): 1 is the first file, the manifest
     *     before it (0) cannot be streamed
     * @return the streaming session
     */
    public StreamingSession startPrivateStreaming(String hash, StreamSource source, byte[] shareKey, int fileNumber) {
        return sessions.computeIfAbsent(key(hash, fileNumber),
                k -> new PrivateStreamingSession(source, fileNumber, this, shareKey));
    }

    public void stopStreaming(String hash, int fileIndex) {
        StreamingSession session = sessions.remove(key(hash, fileIndex));
        if (session != null) {
            session.stop();
        }
    }

    /**
     * Stop every stream of a download that is gone. Otherwise a download that is added again reads from the old one.
     *
     * @param hash the download's info hash
     */
    public void stopStreaming(String hash) {
        String prefix = key(hash, 0).replaceFirst("0$", "");
        for (String key : List.copyOf(sessions.keySet())) {
            StreamingSession session = key.startsWith(prefix) ? sessions.remove(key) : null;
            if (session != null) {
                session.stop();
            }
        }
    }

    public StreamingSession getSession(String hash, int fileIndex) {
        return sessions.get(key(hash, fileIndex));
    }

    public byte[] readData(String hash, int fileIndex, long offset, int length) throws Exception {
        StreamingSession session = getSession(hash, fileIndex);
        if (session == null) {
            throw new IllegalStateException("No streaming session for " + hash);
        }
        return session.readData(offset, length);
    }

    /**
     * Name of the file (last path component), for the content type.
     *
     * @param hash info hash
     * @param fileIndex file index
     * @return file name, or null if unknown
     */
    public String getFileName(String hash, int fileIndex) {
        StreamingSession session = getSession(hash, fileIndex);
        return session != null ? session.getFileName() : null;
    }

    public long getFileSize(String hash, int fileIndex) {
        StreamingSession session = getSession(hash, fileIndex);
        return session != null ? session.getFileSize() : -1;
    }

    /**
     * Reads one file of a private share while it downloads: the plaintext of file {@code plainIndex} of the manifest,
     * read from its encrypted form chunk by chunk, so a video can play before the download is complete.
     */
    static final class PrivateStreamingSession extends StreamingSession {
        private final StreamSource source;
        private final StreamingManager owner;
        private final int plainIndex;
        private final int fileNumber;
        private final byte[] shareKey;
        private volatile StreamingSession manifestStream;
        private volatile StreamingSession fileStream;
        private PrivateShareFiles.Entry entry;
        private List<PrivateShareFiles.Entry> allEntries = List.of();
        private PrivateRangeReader reader;
        private long movieDuration;

        PrivateStreamingSession(StreamSource source, int fileNumber, StreamingManager owner, byte[] shareKey) {
            super(source, fileNumber, owner);
            this.source = source;
            this.owner = owner;
            this.fileNumber = fileNumber;
            this.plainIndex = fileNumber - 1;
            this.shareKey = shareKey;
        }

        private int storedIndex(int number) {
            String wanted = PrivateShareFiles.storedName(number);
            List<com.example.jtorrent.parser.FileEntry> files = source.torrentFile().files();
            for (int i = 0; i < files.size(); i++) {
                List<String> parts = files.get(i).pathComponents();
                if (!parts.isEmpty() && parts.get(parts.size() - 1).equals(wanted)) {
                    return i;
                }
            }
            return -1;
        }

        private synchronized PrivateRangeReader reader() throws Exception {
            if (reader != null) {
                return reader;
            }
            int manifestIndex = storedIndex(0);
            if (manifestIndex < 0) {
                throw new IOException("This is not a private share: its manifest is missing");
            }
            manifestStream = new StreamingSession(source, manifestIndex, owner);
            manifestStream.openWith(opening());
            long manifestSize = manifestStream.getFileSize();
            java.io.ByteArrayOutputStream plain = new java.io.ByteArrayOutputStream();
            PrivateCipher.decrypt(shareKey, 0, new java.io.ByteArrayInputStream(
                    manifestStream.readData(0, (int) Math.min(manifestSize, 16L * 1024 * 1024))), plain);
            List<PrivateShareFiles.Entry> entries = PrivateShareFiles.entriesOf(plain.toByteArray());
            if (plainIndex < 0 || plainIndex >= entries.size()) {
                throw new IndexOutOfBoundsException("No such file in the share");
            }
            entry = entries.get(plainIndex);
            allEntries = entries;
            int storedIndex = storedIndex(fileNumber);
            if (storedIndex < 0) {
                throw new IOException("A file of the share is missing");
            }
            fileStream = new StreamingSession(source, storedIndex, owner);
            fileStream.openWith(opening());
            if (movieDuration != 0) {
                fileStream.playback(movieDuration);
            }
            reader = new PrivateRangeReader(shareKey, fileNumber, entry.size(), fileStream::readData);
            return reader;
        }

        @Override
        public byte[] readData(long offset, int length) throws Exception {
            return reader().read(offset, length);
        }

        @Override
        public List<String> siblingPaths() {
            try {
                reader();
            } catch (Exception e) {
                return List.of();
            }
            List<String> paths = new ArrayList<>();
            for (PrivateShareFiles.Entry sibling : allEntries) {
                paths.add(sibling.path().replace('\\', '/'));
            }
            return paths;
        }

        @Override
        public int siblingStreamIndex(int siblingIndex) {
            return siblingIndex + 1; // the files of a share are numbered from 1; 0 is the manifest
        }

        @Override
        public synchronized void playback(long durationMillis) {
            movieDuration = Math.max(1, durationMillis);
            if (fileStream != null) {
                fileStream.playback(durationMillis);
            }
        }

        @Override
        synchronized long beginRange() {
            if (fileStream != null) {
                fileStream.beginRead();
            }
            return super.beginRange();
        }

        @Override
        void openWith(CompletableFuture<Void> opening) {
            super.openWith(opening);
            StreamingSession manifest = manifestStream;
            if (manifest != null) {
                manifest.openWith(opening);
            }
            StreamingSession stored = fileStream;
            if (stored != null) {
                stored.openWith(opening);
            }
        }

        @Override
        void forgetWindow() {
            // not synchronized: the read that is being given up holds the lock
            StreamingSession manifest = manifestStream;
            if (manifest != null) {
                manifest.forgetWindow();
            }
            StreamingSession stored = fileStream;
            if (stored != null) {
                stored.forgetWindow();
            }
        }

        @Override
        public synchronized void endPlayback() {
            movieDuration = 0;
            if (fileStream != null) {
                fileStream.endPlayback();
            }
        }

        @Override
        public void prioritize(long offset, int length) {
            StreamingSession stored = fileStream; // null until the first read has opened the manifest
            if (stored != null) {
                // the stored file is the encrypted one: each chunk of the plaintext carries its tag
                long chunk = PrivateCipher.CHUNK;
                stored.prioritize(offset / chunk * (chunk + PrivateCipher.TAG) + offset % chunk, length);
            }
        }

        @Override
        public long bufferOffset() {
            StreamingSession stored = fileStream;
            return stored == null ? -1 : stored.bufferOffset();
        }

        @Override
        public StreamProgress progress() {
            StreamingSession stored = fileStream;
            return stored != null ? stored.progress() : null; // not known until the manifest has been read
        }

        @Override
        public long getFileSize() {
            try {
                return reader().plainLength();
            } catch (Exception e) {
                return -1;
            }
        }

        @Override
        public String getFileName() {
            try {
                reader();
            } catch (Exception e) {
                return null;
            }
            String path = entry.path().replace('\\', '/');
            return path.substring(path.lastIndexOf('/') + 1);
        }

        @Override
        void stop() {
            if (manifestStream != null) {
                manifestStream.stop();
            }
            if (fileStream != null) {
                fileStream.stop();
            }
            super.stop();
        }
    }

    /** Reads one file of a torrent while it downloads. */
    public static class StreamingSession {
        private final StreamSource source;
        private final int fileIndex;
        private final StreamingManager owner;
        private final AtomicBoolean running = new AtomicBoolean(true);
        private StreamingPieceSelector selector;
        private long playbackDuration;
        private long generation;
        /** Ends the reads made before the player plays; null when no player is opening the file. */
        private volatile CompletableFuture<Void> opening;
        private volatile long bufferOffset = -1;
        /** Where the player was told to go, until it reads from there; -1 when it is there. */
        private long seekOffset = -1;
        private int seekLength;
        /** The pieces that reads of the player are blocked on. */
        private final List<BitSet> blocked = new ArrayList<>();

        /** The most recent player request, including seeks made directly in mpv. */
        public long bufferOffset() {
            return bufferOffset;
        }
        private CompletableFuture<Void> replaced = new CompletableFuture<>();

        /** Only player-owned HTTP reads supersede prior requests. Other range clients stay independent. */
        public synchronized void playback(long durationMillis) {
            if (durationMillis > 0 || playbackDuration == 0) {
                playbackDuration = Math.max(1, durationMillis);
            }
        }

        /**
         * A player begins to open the file: the reads before it plays can be given up with {@link #abandonOpening}.
         *
         * @return what to hand back when the file is open or nobody wants it any more
         */
        public CompletableFuture<Void> beginOpening() {
            CompletableFuture<Void> begun = new CompletableFuture<>();
            openWith(begun);
            return begun;
        }

        /** The player reads for itself now. */
        public void endOpening(CompletableFuture<Void> begun) {
            if (opening == begun) {
                openWith(null);
            }
        }

        /** End the reads of a file nobody waits for any more, and stop asking the downloader for their pieces first. */
        public void abandonOpening(CompletableFuture<Void> begun) {
            if (begun != null && begun.completeExceptionally(new IOException("The player was stopped")) && opening == begun) {
                forgetWindow();
            }
        }

        void openWith(CompletableFuture<Void> begun) {
            opening = begun;
        }

        CompletableFuture<Void> opening() {
            return opening;
        }

        synchronized void forgetWindow() {
            if (playbackDuration == 0) {
                source.prioritize(new BitSet());
            }
        }

        public synchronized void endPlayback() {
            if (playbackDuration != 0) {
                invalidateRange();
                playbackDuration = 0;
                bufferOffset = -1;
                seekOffset = -1;
                source.prioritize(new BitSet());
            }
        }

        private void invalidateRange() {
            generation++;
            replaced.completeExceptionally(new IOException("Playback moved to another range"));
            replaced = new CompletableFuture<>();
        }

        synchronized long beginRange() {
            seekOffset = -1; // the player asks for what it needs itself now
            if (playbackDuration == 0) {
                return 0;
            }
            invalidateRange();
            return generation;
        }

        /** A new range of a private share, whose reads carry no token. */
        synchronized void beginRead() {
            seekOffset = -1;
        }

        byte[] readRange(long token, long offset, int length) throws Exception {
            return token == 0 ? readData(offset, length) : readAt(token, offset, length);
        }

        /**
         * The window while the player is on its way to another place. It acts on a seek only when the read it is in
         * returns, so that read still gets its pieces; until then only the first piece of the new place is fetched along
         * with them. Pieces are fetched in order: after a jump backwards every further one comes before the piece the
         * player is stuck on, and it stands still with the new scene on disk.
         */
        private void publishSeek(BitSet reading) {
            BitSet pieces = new BitSet();
            reading.stream().filter(piece -> !source.hasPiece(piece)).forEach(pieces::set);
            if (pieces.isEmpty()) {
                publishWindow(seekOffset, seekLength);
                return;
            }
            pieces.or(selector().piecesFor(seekOffset, 1));
            bufferOffset = seekOffset;
            source.playbackWindow(pieces);
        }

        private BitSet blockedPieces() {
            BitSet pieces = new BitSet();
            blocked.forEach(pieces::or);
            return pieces;
        }

        /** Whether a read is the player going on from the place it was told to go to, all of which it has. */
        private boolean arrived(long offset) {
            return offset >= seekOffset && java.util.stream.IntStream
                    .range(selector().pieceAt(seekOffset), selector().pieceAt(offset)).allMatch(source::hasPiece);
        }

        private void publishRead(long offset, int length) {
            if (seekOffset >= 0 && playbackDuration != 0 && !arrived(offset)) {
                BitSet reading = blockedPieces();
                reading.or(selector().piecesFor(offset, length));
                publishSeek(reading);
            } else {
                seekOffset = -1;
                publishWindow(offset, length);
            }
        }

        private void publishWindow(long offset, int length) {
            long bytes = length;
            if (playbackDuration > 1) {
                // Five minutes at average bitrate. A real HTTP range corrects estimates for variable bitrate.
                long ahead = (long) Math.ceil(getFileSize() * (300000.0 / playbackDuration));
                bytes = Math.max(bytes, Math.min(ahead, 2048L * source.torrentFile().pieceLength()));
            }
            BitSet pieces = selector().priorityFor(offset, Math.min(bytes, getFileSize() - offset));
            if (playbackDuration != 0) {
                bufferOffset = offset;
                source.playbackWindow(pieces);
            } else {
                source.prioritize(pieces);
            }
        }

        StreamingSession(StreamSource source, int fileIndex, StreamingManager owner) {
            this.source = source;
            this.fileIndex = fileIndex;
            this.owner = owner;
        }

        synchronized void stop() {
            if (running.getAndSet(false)) {
                invalidateRange();
                playbackDuration = 0;
                bufferOffset = -1;
                source.prioritize(new BitSet());
            }
        }

        /**
         * Ask the downloader for the pieces at a position first, without waiting for them: a player that is about to
         * seek calls this so that the pieces are on their way before it asks for the bytes.
         *
         * @param offset position in the file
         * @param length how many bytes will be read from there
         */
        public void prioritize(long offset, int length) {
            long fileSize = getFileSize();
            if (!running.get() || fileSize <= 0 || offset < 0 || offset >= fileSize || length <= 0) {
                return;
            }
            synchronized (this) {
                // An in-cache seek may keep the existing HTTP connection. Only an actual
                // replacement range should terminate the old reader.
                if (playbackDuration == 0) {
                    publishWindow(offset, length);
                } else {
                    seekOffset = offset;
                    seekLength = length;
                    publishSeek(blockedPieces());
                }
            }
        }

        /**
         * The paths of all the files that belong to the same download, in order: the files of the torrent, or the
         * files inside a private share.
         *
         * @return the paths with {@code /} as separator
         */
        public List<String> siblingPaths() {
            List<String> paths = new ArrayList<>();
            for (com.example.jtorrent.parser.FileEntry sibling : source.torrentFile().files()) {
                paths.add(String.join("/", sibling.pathComponents()));
            }
            return paths;
        }

        /**
         * The number a file out of {@link #siblingPaths()} has in a stream URL.
         *
         * @param siblingIndex the position in {@link #siblingPaths()}
         * @return the number for {@code /stream/{hash}/{number}}
         */
        public int siblingStreamIndex(int siblingIndex) {
            return siblingIndex;
        }

        /**
         * How much of the file is on disk.
         *
         * @return the view; null for a private share's file until its manifest has been read
         */
        public StreamProgress progress() {
            return new StreamProgress(source, fileIndex);
        }

        /**
         * Read bytes of the file. Asks the downloader for the pieces holding them (plus a short lookahead) before any
         * others, waits for just those pieces, then reads the real bytes from disk, crossing piece boundaries.
         *
         * @param offset position in the file
         * @param length number of bytes wanted (clamped at the end of the file)
         * @return the bytes (empty at or past the end of the file)
         * @throws TimeoutException if the pieces do not arrive in time
         * @throws Exception if the read fails
         */
        public byte[] readData(long offset, int length) throws Exception {
            return readAt(0, offset, length);
        }

        private byte[] readAt(long token, long offset, int length) throws Exception {
            if (offset < 0 || length < 0) {
                throw new IllegalArgumentException("offset and length must not be negative");
            }
            if (!running.get()) {
                throw new IllegalStateException("Streaming session stopped");
            }
            long fileSize = getFileSize();
            if (fileSize < 0) {
                throw new IllegalStateException("Torrent metadata not loaded");
            }
            if (offset >= fileSize || length == 0) {
                return new byte[0];
            }
            int wanted = (int) Math.min(length, fileSize - offset);
            StreamingPieceSelector selector = selector();

            CompletableFuture<Void> cancellation;
            BitSet needed = selector.piecesFor(offset, wanted);
            synchronized (this) {
                if (token != 0 && token != generation) {
                    throw new IOException("Playback moved to another range");
                }
                cancellation = token == 0 ? opening : replaced;
                if (cancellation != null && cancellation.isCompletedExceptionally()) {
                    throw new IOException("The player was stopped");
                }
                publishRead(offset, wanted);
                blocked.add(needed);
            }
            try {
                awaitPieces(needed, cancellation);
            } finally {
                synchronized (this) {
                    blocked.removeIf(pieces -> pieces == needed);
                    if (seekOffset >= 0 && running.get()) {
                        publishSeek(blockedPieces()); // the player is free to go: now the whole window
                    }
                }
            }

            int pieceLength = source.torrentFile().pieceLength();
            byte[] result = new byte[wanted];
            long position = selector.fileStart() + offset;
            int copied = 0;
            while (copied < wanted) {
                int piece = (int) (position / pieceLength);
                int inPiece = (int) (position % pieceLength);
                int chunk = Math.min(wanted - copied, pieceLength - inPiece);
                byte[] bytes = source.readBlock(piece, inPiece, chunk);
                if (bytes == null || bytes.length != chunk) {
                    throw new IOException("Short read of piece " + piece + " at " + inPiece);
                }
                System.arraycopy(bytes, 0, result, copied, chunk);
                copied += chunk;
                position += chunk;
            }
            return result;
        }

        private synchronized StreamingPieceSelector selector() {
            if (selector == null) {
                selector = new StreamingPieceSelector(source.torrentFile(), fileIndex, LOOKAHEAD_PIECES);
            }
            return selector;
        }

        private void awaitPieces(BitSet pieces, CompletableFuture<Void> cancellation) throws Exception {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int piece = pieces.nextSetBit(0); piece >= 0; piece = pieces.nextSetBit(piece + 1)) {
                futures.add(source.whenPieceComplete(piece));
            }
            try {
                CompletableFuture<Void> ready = CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]));
                CompletableFuture<?> result = cancellation == null ? ready : CompletableFuture.anyOf(ready, cancellation);
                Long override = owner.readTimeoutMillis;
                try {
                    result.get(override == null ? DEFAULT_READ_TIMEOUT_MILLIS : override, TimeUnit.MILLISECONDS);
                } catch (TimeoutException stalled) {
                    if (override != null || !source.waitingForPeers()) {
                        throw stalled;
                    }
                    // Keep the same cancellable read. A newer seek must still take over immediately.
                    result.get(RECOVERY_GRACE_MILLIS, TimeUnit.MILLISECONDS);
                }
            } catch (java.util.concurrent.ExecutionException e) {
                if (e.getCause() instanceof Exception cause) {
                    throw cause;
                }
                throw e;
            }
        }

        /**
         * Name of the file.
         *
         * @return last path component, or null if the metadata is not loaded
         */
        public String getFileName() {
            TorrentFile torrentFile = source.torrentFile();
            if (torrentFile == null || fileIndex < 0 || fileIndex >= torrentFile.files().size()) {
                return null;
            }
            java.util.List<String> parts = torrentFile.files().get(fileIndex).pathComponents();
            return parts.isEmpty() ? null : parts.get(parts.size() - 1);
        }

        public long getFileSize() {
            TorrentFile torrentFile = source.torrentFile();
            if (torrentFile == null || torrentFile.files() == null || fileIndex < 0
                    || fileIndex >= torrentFile.files().size()) {
                return -1;
            }
            return torrentFile.files().get(fileIndex).length();
        }
    }
}
