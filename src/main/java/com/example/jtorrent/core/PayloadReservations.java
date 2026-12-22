package com.example.jtorrent.core;

import com.example.jtorrent.parser.FileEntry;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Paused entries still own their files. A conflicting batch must leave no partial claim. */
final class PayloadReservations {
    private final Map<Path, Claim> owners = new HashMap<>();

    final class Claim {
        private final Set<Path> held = new HashSet<>();
        private boolean released;

        void reserve(Path directory, List<FileEntry> files) throws IOException {
            Set<Path> requested = new HashSet<>();
            for (FileEntry file : files) {
                requested.add(directory.resolve(file.path()).normalize());
                if (file.canUseOriginalPath()) {
                    try {
                        // DiskManager can also open a previously seeded name.
                        requested.add(directory.resolve(file.originalPath()).normalize());
                    } catch (InvalidPathException unsupported) {
                        // Only the safe name is expressible on this filesystem.
                    }
                }
            }
            synchronized (owners) {
                if (released) {
                    throw new IOException("Torrent was removed before storage opened");
                }
                for (Path path : requested) {
                    Claim other = owners.get(path);
                    if (other != null && other != this) {
                        throw new IOException("Another torrent owns " + path.getFileName()
                                + ". Add this torrent in a different download folder.");
                    }
                }
                for (Path path : requested) {
                    owners.put(path, this);
                }
                held.addAll(requested);
            }
        }

        void release() {
            synchronized (owners) {
                released = true;
                for (Path path : held) {
                    owners.remove(path, this);
                }
                held.clear();
            }
        }
    }
}
