package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * The files this process writes or seeds, where the user's other PeerNexus processes can see them. Each process keeps
 * one file of hashed paths and holds an OS lock on it, so the claims of a process that crashed end with it. Processes
 * may seed the same complete files together; one that writes needs them for itself.
 *
 * <p>Processes of other users, in other containers or on other computers are not seen.
 */
final class DestinationClaims {
    static final String DIRECTORY = "peernexus.claims.dir";

    private static final Logger LOGGER = Logger.getLogger("DestinationClaims");
    private static final int HASH = 16;
    private static final int RECORD = HASH + 1;
    /** Beyond any data: a Windows lock also refuses reads of the bytes it covers. */
    private static final long LOCK_BYTE = Long.MAX_VALUE - 1;
    private static final long PATIENCE = TimeUnit.SECONDS.toNanos(5);

    private static final Map<Object, Map<Key, Boolean>> CLAIMS = new IdentityHashMap<>();
    private static Path ownPath;
    // Kept open for the life of the process. RandomAccessFile, because interrupting a FileChannel closes it.
    private static RandomAccessFile own;
    private static boolean warned;

    private DestinationClaims() {
    }

    /** Another process has the file. */
    static final class Taken extends IOException {
        private static final long serialVersionUID = 1L;

        Taken(Path path) {
            super("Another PeerNexus process is using " + path.getFileName()
                    + ". Close it, or add this torrent in a different download folder.");
        }
    }

    private record Key(long high, long low) {
        // by hand, as the ones a record comes with are slow in the native engine
        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && high == key.high && low == key.low;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(high ^ low);
        }

        static Key of(Path path) {
            String name = path.toString();
            if (path.getFileSystem().getSeparator().equals("\\")) {
                name = name.toLowerCase(Locale.ROOT);
            }
            try {
                var digest = java.nio.ByteBuffer.wrap(MessageDigest.getInstance("SHA-256")
                        .digest(name.getBytes(StandardCharsets.UTF_8)));
                return new Key(digest.getLong(), digest.getLong());
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Claim files for an owner, in addition to what it has.
     *
     * @param writer false when the files are complete and only read
     * @throws Taken if another process has one of them and either side writes
     */
    static synchronized void claim(Object owner, Set<Path> paths, boolean writer) throws Taken {
        Map<Key, Path> wanted = new HashMap<>();
        for (Path path : paths) {
            wanted.put(Key.of(path), path);
        }
        try (RandomAccessFile mutex = enter()) {
            refuseTaken(wanted, writer);
            Map<Key, Boolean> held = CLAIMS.computeIfAbsent(owner, ignored -> new HashMap<>());
            wanted.keySet().forEach(key -> held.merge(key, writer, Boolean::logicalOr));
            publish();
        } catch (Taken taken) {
            throw taken;
        } catch (IOException unavailable) {
            // A read-only home folder must not stop downloads. Only the check across processes is lost.
            if (!warned) {
                warned = true;
                LOGGER.warn("Cannot see which files other PeerNexus processes use: %s", unavailable.getMessage());
            }
        }
    }

    static synchronized void release(Object owner) {
        if (CLAIMS.remove(owner) == null || own == null) {
            return;
        }
        try (RandomAccessFile mutex = enter()) {
            publish();
        } catch (IOException e) {
            LOGGER.warn("Cannot release files for other PeerNexus processes: %s", e.getMessage());
        }
    }

    private static Path directory() throws IOException {
        String chosen = System.getProperty(DIRECTORY);
        return Files.createDirectories(chosen != null ? Path.of(chosen)
                : Path.of(System.getProperty("user.home"), ".peernexus", "claims"));
    }

    /** One process at a time looks at and changes the claims. Closing the file lets the next one in. */
    private static RandomAccessFile enter() throws IOException {
        RandomAccessFile mutex = new RandomAccessFile(directory().resolve("mutex").toFile(), "rw");
        try {
            long start = System.nanoTime();
            while (mutex.getChannel().tryLock() == null) {
                if (System.nanoTime() - start > PATIENCE) {
                    throw new IOException("another process keeps the list of claims locked");
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
            return mutex;
        } catch (IOException | RuntimeException e) {
            mutex.close();
            throw e;
        }
    }

    private static void refuseTaken(Map<Key, Path> wanted, boolean writer) throws IOException {
        Set<Path> abandoned = new HashSet<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory(), "*.claims")) {
            for (Path file : files) {
                // On Unix, closing any handle to our own file would drop our lock on it.
                if (file.equals(ownPath)) {
                    continue;
                }
                try (RandomAccessFile other = new RandomAccessFile(file.toFile(), "rw")) {
                    try (FileLock free = other.getChannel().tryLock(LOCK_BYTE, 1, false)) {
                        if (free != null) {
                            abandoned.add(file);
                            continue;
                        }
                    }
                    byte[] records = new byte[Math.toIntExact(other.length())];
                    other.readFully(records);
                    var buffer = java.nio.ByteBuffer.wrap(records);
                    while (buffer.remaining() >= RECORD) {
                        Path path = wanted.get(new Key(buffer.getLong(), buffer.getLong()));
                        boolean otherWrites = buffer.get() != 0;
                        if (path != null && (writer || otherWrites)) {
                            throw new Taken(path);
                        }
                    }
                }
            }
        }
        for (Path file : abandoned) {
            Files.deleteIfExists(file);
        }
    }

    private static void publish() throws IOException {
        if (own == null) {
            Path path = directory().resolve(UUID.randomUUID() + ".claims");
            RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw");
            if (file.getChannel().tryLock(LOCK_BYTE, 1, false) == null) {
                file.close();
                throw new IOException("cannot lock " + path.getFileName());
            }
            own = file;
            ownPath = path;
        }
        Map<Key, Boolean> all = new HashMap<>();
        CLAIMS.values().forEach(held -> held.forEach((key, writes) -> all.merge(key, writes, Boolean::logicalOr)));
        var buffer = java.nio.ByteBuffer.allocate(Math.multiplyExact(all.size(), RECORD));
        all.forEach((key, writes) -> buffer.putLong(key.high()).putLong(key.low()).put((byte) (writes ? 1 : 0)));
        own.setLength(buffer.capacity());
        own.seek(0);
        own.write(buffer.array());
    }
}
