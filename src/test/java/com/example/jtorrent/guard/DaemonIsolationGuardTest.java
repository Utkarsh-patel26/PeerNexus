package com.example.jtorrent.guard;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.DaemonMain;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The headless daemon is built as a native executable, which includes every class its entry point can reach. Nothing of
 * JavaFX or of the window application may be reachable from {@link DaemonMain}: it would not build without the toolkit,
 * and the executable would carry a window system it never uses.
 */
class DaemonIsolationGuardTest {

    private static final String PACKAGE_PATH = "com/example/jtorrent/";

    /** Every class name (internal form) the daemon can reach, own and foreign, by the constant pools. */
    private static Set<String> reachedFromDaemon() throws Exception {
        Path root = Paths.get(DaemonMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Deque<String> pending = new ArrayDeque<>();
        Set<String> reached = new TreeSet<>();
        pending.add(DaemonMain.class.getName().replace('.', '/'));
        Set<String> visited = new HashSet<>();
        while (!pending.isEmpty()) {
            String name = pending.pop();
            if (!visited.add(name)) {
                continue;
            }
            reached.add(name);
            Path file = root.resolve(name + ".class");
            if (!name.startsWith(PACKAGE_PATH) || !Files.exists(file)) {
                continue;
            }
            pending.addAll(ReachabilityGuardTest.referencesOf(file));
        }
        return reached;
    }

    @Test
    void nothingOfJavaFxIsReachableFromTheDaemon() throws Exception {
        Set<String> javafx = new TreeSet<>();
        for (String name : reachedFromDaemon()) {
            if (name.startsWith("javafx/") || name.startsWith("com/sun/javafx/")) {
                javafx.add(name);
            }
        }

        assertThat(javafx).as("JavaFX classes the daemon can reach").isEmpty();
    }

    @Test
    void ofTheWindowApplicationOnlyThePresentersAreReachableFromTheDaemon() throws Exception {
        Set<String> window = new TreeSet<>();
        for (String name : reachedFromDaemon()) {
            if (name.startsWith(PACKAGE_PATH + "gui/") && !name.startsWith(PACKAGE_PATH + "gui/presenter/")) {
                window.add(name);
            }
        }

        assertThat(window).as("window application classes the daemon can reach").isEmpty();
    }

    @Test
    void theScanReachesTheServerTheDaemonRuns() throws Exception {
        assertThat(reachedFromDaemon()).contains(PACKAGE_PATH + "web/HeadlessServer", PACKAGE_PATH + "cli/Cli");
    }
}
