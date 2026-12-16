package com.example.jtorrent.web;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Finds the folder of the built browser interface. The one named with {@code --ui-dir} wins; otherwise the first of the
 * usual places that holds an {@code index.html}: a {@code ui} folder next to the program, then {@code ui/dist} in the
 * working directory (a source checkout).
 */
final class UiLocator {

    private UiLocator() {
    }

    /**
     * Pick the folder to serve.
     *
     * @param explicit the folder the user named, or null
     * @param candidates places to look when none was named, best first
     * @return the folder, empty when there is none
     * @throws IllegalArgumentException when the named folder holds no {@code index.html}
     */
    static Optional<Path> find(Path explicit, List<Path> candidates) {
        if (explicit != null) {
            if (!Files.isRegularFile(explicit.resolve("index.html"))) {
                throw new IllegalArgumentException("--ui-dir " + explicit + " has no index.html: build the interface "
                        + "first (cd ui && npm ci && npm run build)");
            }
            return Optional.of(explicit);
        }
        return candidates.stream().filter(dir -> Files.isRegularFile(dir.resolve("index.html"))).findFirst();
    }

    /**
     * The usual places for the interface.
     *
     * @return folders to look in, best first
     */
    static List<Path> usualPlaces() {
        List<Path> places = new ArrayList<>();
        try {
            Path program = Path.of(UiLocator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path folder = Files.isDirectory(program) ? program : program.getParent();
            if (folder != null) {
                places.add(folder.resolve("ui"));
                if (folder.getParent() != null) {
                    places.add(folder.getParent().resolve("ui"));
                }
            }
        } catch (URISyntaxException | RuntimeException e) {
            // no known location for the program: the working directory is still tried
        }
        places.add(Path.of("ui", "dist"));
        return places;
    }
}
