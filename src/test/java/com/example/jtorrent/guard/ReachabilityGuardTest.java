package com.example.jtorrent.guard;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.Main;
import com.example.jtorrent.gui.JTorrentApplication;
import com.example.jtorrent.web.HeadlessServer;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every production class must be reachable from one of the three entry points: {@link Main}, {@link JTorrentApplication}
 * and {@link HeadlessServer}. The class graph is read from the compiled classes (every class named in a constant pool,
 * which covers calls, fields, types in signatures, lambdas and annotations). A class nothing reaches is dead code: wire it
 * in or delete it.
 */
class ReachabilityGuardTest {

    /**
     * Classes whose wiring is a later item of the fix plan, with the item that wires them. An entry must be deleted from
     * here by that item; a class listed here that has become reachable fails the test, so the list cannot go stale. It is
     * empty once C10 is done.
     */
    private static final Map<String, String> WIRED_BY_LATER_ITEM = Map.ofEntries(
            Map.entry("com.example.jtorrent.events.DhtStatsEvent", "C10"),
            Map.entry("com.example.jtorrent.events.PeerConnectedEvent", "C10"),
            Map.entry("com.example.jtorrent.events.PeerDisconnectedEvent", "C10"),
            Map.entry("com.example.jtorrent.events.TorrentStateChangedEvent", "C10"),
            Map.entry("com.example.jtorrent.events.TrackerResponseEvent", "C10"),
            Map.entry("com.example.jtorrent.gui.components.LogViewerPanel", "C8"),
            Map.entry("com.example.jtorrent.gui.components.SpeedGraph", "C8"),
            Map.entry("com.example.jtorrent.logging.DiagnosticDump", "C9"),
            Map.entry("com.example.jtorrent.logging.LogEntry", "C9"),
            Map.entry("com.example.jtorrent.logging.LogStore", "C9"),
            Map.entry("com.example.jtorrent.logging.PerformanceMetrics", "C9"),
            Map.entry("com.example.jtorrent.logging.RotatingFileLogger", "C9"));

    private static final String PACKAGE_PATH = "com/example/jtorrent/";
    private static final Pattern DESCRIPTOR_CLASS = Pattern.compile("L(com/example/jtorrent/[A-Za-z0-9_$/]+);");

    private static Path classesRoot() throws URISyntaxException {
        return Paths.get(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    /** Class names (internal form) a class file refers to. */
    static Set<String> referencesOf(Path classFile) throws IOException {
        Set<String> references = new HashSet<>();
        try (InputStream raw = Files.newInputStream(classFile); DataInputStream in = new DataInputStream(raw)) {
            in.readInt();
            in.readUnsignedShort();
            in.readUnsignedShort();
            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            int[] classIndex = new int[count];
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> utf8[i] = in.readUTF();
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++;
                    }
                    case 7 -> classIndex[i] = in.readUnsignedShort();
                    case 8, 16, 19, 20 -> in.skipBytes(2);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IOException("Unknown constant pool tag " + tag + " in " + classFile);
                }
            }
            for (int i = 1; i < count; i++) {
                if (classIndex[i] != 0 && utf8[classIndex[i]] != null) {
                    String name = utf8[classIndex[i]];
                    while (name.startsWith("[")) {
                        name = name.substring(1);
                    }
                    if (name.startsWith("L") && name.endsWith(";")) {
                        name = name.substring(1, name.length() - 1);
                    }
                    references.add(name);
                }
                if (utf8[i] != null && utf8[i].contains("com/example/jtorrent/")) {
                    Matcher matcher = DESCRIPTOR_CLASS.matcher(utf8[i]);
                    while (matcher.find()) {
                        references.add(matcher.group(1));
                    }
                }
            }
        }
        return references;
    }

    private static String outermost(String internalName) {
        int dollar = internalName.indexOf('$');
        return dollar < 0 ? internalName : internalName.substring(0, dollar);
    }

    @Test
    void everyProductionClassIsReachableFromMainTheGuiOrTheHeadlessServer() throws Exception {
        Path root = classesRoot();
        Set<String> all = new TreeSet<>();
        try (Stream<Path> files = Files.walk(root.resolve(PACKAGE_PATH))) {
            files.filter(p -> p.toString().endsWith(".class")).forEach(p -> {
                String relative = root.relativize(p).toString().replace(File.separatorChar, '/');
                all.add(relative.substring(0, relative.length() - ".class".length()));
            });
        }
        Deque<String> pending = new ArrayDeque<>();
        Set<String> reached = new HashSet<>();
        for (Class<?> entry : new Class<?>[] {Main.class, JTorrentApplication.class, HeadlessServer.class}) {
            pending.add(entry.getName().replace('.', '/'));
        }
        while (!pending.isEmpty()) {
            String name = pending.pop();
            if (!reached.add(name) || !all.contains(name)) {
                continue;
            }
            for (String reference : referencesOf(root.resolve(name + ".class"))) {
                if (reference.startsWith(PACKAGE_PATH) && !reached.contains(reference)) {
                    pending.add(reference);
                }
            }
        }
        Set<String> reachedOutermost = new HashSet<>();
        reached.forEach(name -> reachedOutermost.add(outermost(name)));
        Set<String> unreachable = new TreeSet<>();
        for (String name : all) {
            if (!reachedOutermost.contains(outermost(name))) {
                unreachable.add(outermost(name).replace('/', '.'));
            }
        }

        Set<String> stale = new TreeSet<>(WIRED_BY_LATER_ITEM.keySet());
        stale.removeAll(unreachable);
        assertThat(stale).as("listed as waiting for wiring but already reachable: remove them from the list").isEmpty();
        unreachable.removeAll(WIRED_BY_LATER_ITEM.keySet());
        assertThat(unreachable).as("production classes no entry point reaches").isEmpty();
    }

    @Test
    void theClassGraphReaderSeesTheCallsOfARealClass() throws Exception {
        Path root = classesRoot();

        Set<String> references = referencesOf(root.resolve("com/example/jtorrent/Main.class"));

        assertThat(references).contains("com/example/jtorrent/cli/Cli", "com/example/jtorrent/web/HeadlessServer");
    }
}
