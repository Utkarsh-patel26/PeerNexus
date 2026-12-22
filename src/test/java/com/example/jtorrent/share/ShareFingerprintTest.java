package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShareFingerprintTest {
    @Test
    void sameSizeEditWithinOneMillisecondIsVisibleOnPreciseFilesystems(@TempDir Path root) throws Exception {
        Path file = Files.writeString(root.resolve("data"), "abc");
        Instant start = Instant.parse("2025-01-01T00:00:00Z");
        Files.setLastModifiedTime(file, FileTime.from(start));
        FileTime first = Files.getLastModifiedTime(file);
        ShareFingerprint before = ShareFingerprint.capture(root);
        Files.writeString(file, "xyz");
        Files.setLastModifiedTime(file, FileTime.from(start.plusNanos(500000)));
        FileTime second = Files.getLastModifiedTime(file);
        if (first.equals(second)) {
            // A coarse filesystem exposes no time change yet. Verify its next observable timestamp too.
            assertThat(before.differences(ShareFingerprint.capture(root))).isEmpty();
            Files.setLastModifiedTime(file, FileTime.from(start.plusSeconds(4)));
        }
        assertThat(before.differences(ShareFingerprint.capture(root))).containsExactly("data changed");
    }

    @Test
    void nestedNamesAndSingleFilesStillReportDeletionAndResize(@TempDir Path root) throws Exception {
        Path child = Files.createDirectory(root.resolve("child"));
        Path file = Files.writeString(child.resolve("a"), "a");
        var folder = ShareFingerprint.capture(root);
        var single = ShareFingerprint.capture(file);
        Files.writeString(file, "longer");
        assertThat(single.differences(ShareFingerprint.capture(file))).containsExactly("a changed");
        Files.delete(file);
        assertThat(folder.differences(ShareFingerprint.capture(root))).containsExactly(root.relativize(file) + " is gone");
    }
}
