package com.example.jtorrent.share;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Compile against the engine jar, then run with the helper classes and jar on the classpath. */
public final class ShareWriterCheck {
    private static ShareStore.Entry entry(String name, ShareStatus status) {
        return new ShareStore.Entry(name, name, name + ".torrent", 123L, status,
                ShareTerms.NONE, 0, null, null);
    }

    private static void worker(Path root, String id) throws Exception {
        var store = new ShareStore(root);
        if (!store.load().isEmpty()) throw new AssertionError("initial state");
        Files.createFile(root.resolve(id + ".ready"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!Files.exists(root.resolve("go"))) {
            if (System.nanoTime() > deadline) throw new AssertionError("barrier");
            Thread.sleep(25);
        }
        var live = List.of(entry(id, ShareStatus.SHARING));
        store.commit(List.of(), live);
        var paused = List.of(entry(id, ShareStatus.PAUSED));
        store.commit(live, paused);
        if (id.equals("two")) store.commit(paused, List.of());
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 2) {
            worker(Path.of(args[0]), args[1]);
            return;
        }
        var root = Files.createTempDirectory("peernexus-writer-");
        var processes = new java.util.ArrayList<Process>();
        var ids = List.of("one", "two", "three");
        try {
            for (String id : ids) {
                processes.add(new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                        "-Xmx32m", "-XX:ActiveProcessorCount=1", "-cp", System.getProperty("java.class.path"),
                        ShareWriterCheck.class.getName(), root.toString(), id).inheritIO().start());
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (ids.stream().anyMatch(id -> !Files.exists(root.resolve(id + ".ready")))) {
                if (System.nanoTime() > deadline || processes.stream().anyMatch(p -> !p.isAlive())) {
                    throw new AssertionError("worker startup");
                }
                Thread.sleep(25);
            }
            Files.createFile(root.resolve("go"));
            for (Process process : processes) {
                if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    throw new AssertionError("worker failed");
                }
            }
            var result = new ShareStore(root).load();
            if (result.size() != 2 || !result.contains(entry("one", ShareStatus.PAUSED))
                    || !result.contains(entry("three", ShareStatus.PAUSED))) throw new AssertionError("merged list");
            System.out.println("Three JVMs passed concurrent add, pause, remove and reopen");
        } finally {
            for (Process p : processes) if (p.isAlive()) p.destroyForcibly().waitFor();
            try (var files = Files.list(root)) {
                for (Path path : files.toList()) Files.delete(path);
            }
            Files.delete(root);
        }
    }
}
