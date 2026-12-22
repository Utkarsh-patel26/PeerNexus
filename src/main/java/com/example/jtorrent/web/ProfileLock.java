package com.example.jtorrent.web;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;

/** Leave the sidecar in place. Deleting it could let two processes lock different files. */
public final class ProfileLock implements AutoCloseable {
    // Closing a second channel can release process-wide locks on Unix.
    private static final Set<Path> OWNED = new HashSet<>();
    private final FileChannel channel;
    private final Path path;

    private ProfileLock(Path path, FileChannel channel) {
        this.path = path;
        this.channel = channel;
    }

    private static final class Busy extends IOException {
        private static final long serialVersionUID = 1L;

        Busy(String message) {
            super(message);
        }
    }

    static ProfileLock settings(Path config) throws IOException {
        return acquire(config.resolveSibling(config.getFileName() + ".server.lock"), "settings file");
    }

    static ProfileLock state(String directory) throws IOException {
        return acquire(Path.of(directory, ".server.lock"), "state directory");
    }

    static Path inbox(Path config) {
        return config.resolveSibling(config.getFileName() + ".handoff");
    }

    /** An OS link follows the settings owner even while a profile switch is pending. */
    public static int runWriter(Path config, boolean needsState, String link,
            java.util.concurrent.Callable<Integer> standalone) throws Exception {
        ProfileLock owner;
        try {
            owner = settings(config);
        } catch (Busy conflict) {
            if (link == null) {
                throw conflict;
            }
            if (com.example.jtorrent.cli.InstanceHandoff.forward(inbox(config), link)) {
                return 0;
            }
            throw new IOException("Cannot deliver link. Open the running PeerNexus window and try again.");
        }
        try (owner) {
            if (!needsState) {
                return standalone.call();
            }
            String directory = new com.example.jtorrent.config.ConfigStore(config).load().getStateDirectory();
            try (ProfileLock profile = state(directory)) {
                return standalone.call();
            }
        }
    }

    private static synchronized ProfileLock acquire(Path file, String resource) throws IOException {
        Path parent = Files.createDirectories(file.toAbsolutePath().getParent()).toRealPath();
        Path path = parent.resolve(file.getFileName());
        String conflict = "Another PeerNexus process owns this " + resource
                + ". Close it or choose a separate configuration and state directory.";
        if (OWNED.contains(path)) {
            throw new Busy(conflict);
        }
        FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (channel.tryLock() == null) {
                throw new Busy(conflict);
            }
            OWNED.add(path);
            return new ProfileLock(path, channel);
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (ProfileLock.class) {
            channel.close();
            OWNED.remove(path);
        }
    }
}
