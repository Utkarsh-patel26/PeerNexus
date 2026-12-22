package com.example.jtorrent.share;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;

/** Compile against a release jar. Use the same generated layout for each run. */
public final class ShareScanBench {
    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        Path root = Files.createTempDirectory("pn-scan-");
        try {
            for (int d = 0; d < 16; d++) {
                Path dir = Files.createDirectory(root.resolve("folder" + d));
                for (int i = 0; i < 64; i++) Files.writeString(dir.resolve("file" + i), "fixture");
            }
            ShareFingerprint saved = ShareFingerprint.capture(root);
            System.out.println("trial,nanoseconds,allocated_bytes");
            for (int trial = -5; trial < 12; trial++) {
                long before = bean.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                if (!saved.differences(ShareFingerprint.capture(root)).isEmpty()) throw new AssertionError();
                long ns = System.nanoTime() - start;
                long bytes = bean.getCurrentThreadAllocatedBytes() - before;
                if (trial >= 0) System.out.printf("%d,%d,%d%n", trial, ns, bytes);
            }
            Files.writeString(root.resolve("folder0/file5"), "new bytes");
            if (saved.differences(ShareFingerprint.capture(root)).size() != 1) throw new AssertionError();
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
