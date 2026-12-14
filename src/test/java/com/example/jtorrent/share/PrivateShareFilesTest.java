package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PrivateShareFilesTest {

    @TempDir
    Path tempDir;

    private final byte[] key = PrivateShareFiles.newKey();

    private Path folderShare() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("src/Holiday photos"));
        Files.createDirectories(root.resolve("2024/summer"));
        byte[] big = new byte[200_000];
        new Random(1).nextBytes(big);
        Files.write(root.resolve("2024/summer/beach.bin"), big);
        Files.write(root.resolve("empty.txt"), new byte[0]);
        Files.writeString(root.resolve("café ☕.txt"), "SECRET-MARKER-TEXT ".repeat(100), StandardCharsets.UTF_8);
        return root;
    }

    private static List<Path> files(Path folder) throws IOException {
        try (Stream<Path> walk = Files.walk(folder)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        }
    }

    @Test
    void aFolderComesOutByteForByteIncludingNestedUnicodeAndEmptyFiles() throws Exception {
        Path root = folderShare();
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(root, tempDir.resolve("cache"), key, () -> false);

        Path out = PrivateShareFiles.decrypt(cache.folder(), key, tempDir.resolve("received"));

        assertThat(out.getFileName().toString()).isEqualTo("Holiday photos");
        assertThat(Files.readAllBytes(out.resolve("2024/summer/beach.bin")))
                .isEqualTo(Files.readAllBytes(root.resolve("2024/summer/beach.bin")));
        assertThat(out.resolve("empty.txt")).exists().isEmptyFile();
        assertThat(Files.readString(out.resolve("café ☕.txt"), StandardCharsets.UTF_8))
                .isEqualTo(Files.readString(root.resolve("café ☕.txt"), StandardCharsets.UTF_8));
        assertThat(cache.files()).isEqualTo(3);
    }

    @Test
    void aSingleFileComesOutUnderItsOwnName() throws Exception {
        Path file = tempDir.resolve("notes.txt");
        Files.writeString(file, "just one file", StandardCharsets.UTF_8);
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(file, tempDir.resolve("cache"), key, () -> false);

        Path out = PrivateShareFiles.decrypt(cache.folder(), key, tempDir.resolve("received"));

        assertThat(out).isEqualTo(tempDir.resolve("received/notes.txt"));
        assertThat(Files.readString(out)).isEqualTo("just one file");
    }

    @Test
    void theCacheHoldsNoPlaintextAndNoOriginalNames() throws Exception {
        Path root = folderShare();
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(root, tempDir.resolve("cache"), key, () -> false);

        assertThat(PrivateShareFiles.looksPrivate(cache.folder().getFileName().toString())).isTrue();
        for (Path file : files(cache.folder())) {
            String bytes = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            assertThat(bytes).doesNotContain("SECRET-MARKER").doesNotContain("beach").doesNotContain("Holiday")
                    .doesNotContain("empty.txt");
            assertThat(file.getFileName().toString()).matches("[0-9]{8}\\.pnx");
        }
        long total = 0;
        for (Path file : files(cache.folder())) {
            total += Files.size(file);
        }
        assertThat(total).isEqualTo(cache.encryptedBytes());
        assertThat(PrivateShareFiles.estimate(root)).isGreaterThanOrEqualTo(cache.encryptedBytes()
                - PrivateCipher.encryptedLength(0) * 4);
    }

    @Test
    void aWrongKeyGivesAClearErrorAndLeavesNothingBehind() throws Exception {
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(folderShare(), tempDir.resolve("cache"), key,
                () -> false);
        Path received = tempDir.resolve("received");

        assertThatThrownBy(() -> PrivateShareFiles.decrypt(cache.folder(), PrivateShareFiles.newKey(), received))
                .isInstanceOf(PrivateCipher.AuthenticationException.class).hasMessageContaining("key is wrong");
        assertThat(received).satisfiesAnyOf(path -> assertThat(path).doesNotExist(),
                path -> assertThat(files(path)).isEmpty());
    }

    @Test
    void aTamperedFileIsDetectedAndNoPartialOutputRemains() throws Exception {
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(folderShare(), tempDir.resolve("cache"), key,
                () -> false);
        Path victim = cache.folder().resolve("00000003.pnx");
        byte[] bytes = Files.readAllBytes(victim);
        bytes[bytes.length / 2] ^= 0x40;
        Files.write(victim, bytes);
        Path received = tempDir.resolve("received");

        assertThatThrownBy(() -> PrivateShareFiles.decrypt(cache.folder(), key, received))
                .isInstanceOf(PrivateCipher.AuthenticationException.class);
        assertThat(received).satisfiesAnyOf(path -> assertThat(path).doesNotExist(),
                path -> assertThat(files(path)).isEmpty());
    }

    @Test
    void aMissingOrTruncatedFileIsReportedNotDecryptedToTheWrongThing() throws Exception {
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(folderShare(), tempDir.resolve("cache"), key,
                () -> false);
        Files.delete(cache.folder().resolve("00000001.pnx"));

        assertThatThrownBy(() -> PrivateShareFiles.decrypt(cache.folder(), key, tempDir.resolve("received")))
                .isInstanceOf(PrivateCipher.AuthenticationException.class).hasMessageContaining("missing");
    }

    @Test
    void aFolderThatIsNotAPrivateShareIsSaidSo() throws Exception {
        Path plain = Files.createDirectories(tempDir.resolve("plain"));
        Files.writeString(plain.resolve("a.txt"), "x");

        assertThatThrownBy(() -> PrivateShareFiles.decrypt(plain, key, tempDir.resolve("received")))
                .isInstanceOf(IOException.class).hasMessageContaining("not a private share");
    }

    /** Someone who holds the key (the sender) can write any manifest: names must not be able to leave the folder. */
    @Test
    void aManifestWithPathsThatEscapeIsRefusedAndWritesNothingOutside() throws Exception {
        for (String evil : new String[] {"../escape.txt", "a/../../escape.txt", "/etc/passwd", "C:\\x\\y", "a//b",
            "a/./b", "con:x", ""}) {
            Path cache = Files.createDirectories(tempDir.resolve("evil-" + Math.abs(evil.hashCode())));
            writeManifest(cache, evil, 5);
            try (OutputStream out = Files.newOutputStream(cache.resolve("00000001.pnx"))) {
                PrivateCipher.encrypt(key, 1, new java.io.ByteArrayInputStream("12345".getBytes()), out);
            }
            Path received = tempDir.resolve("received-" + Math.abs(evil.hashCode()));

            assertThatThrownBy(() -> PrivateShareFiles.decrypt(cache, key, received)).as("path '%s'", evil)
                    .isInstanceOf(IOException.class);

            assertThat(tempDir.resolve("escape.txt")).doesNotExist();
            assertThat(received.resolve("escape.txt")).doesNotExist();
        }
    }

    @Test
    void aManifestThatLiesAboutASizeIsRefused() throws Exception {
        Path cache = Files.createDirectories(tempDir.resolve("lie"));
        writeManifest(cache, "a.txt", 999);
        try (OutputStream out = Files.newOutputStream(cache.resolve("00000001.pnx"))) {
            PrivateCipher.encrypt(key, 1, new java.io.ByteArrayInputStream("12345".getBytes()), out);
        }

        assertThatThrownBy(() -> PrivateShareFiles.decrypt(cache, key, tempDir.resolve("received")))
                .isInstanceOf(PrivateCipher.AuthenticationException.class).hasMessageContaining("wrong size");
    }

    @Test
    void aNameThatAlreadyExistsIsNeverOverwritten() throws Exception {
        Path file = tempDir.resolve("notes.txt");
        Files.writeString(file, "new content");
        PrivateShareFiles.Encrypted cache = PrivateShareFiles.encrypt(file, tempDir.resolve("cache"), key, () -> false);
        Path received = Files.createDirectories(tempDir.resolve("received"));
        Files.writeString(received.resolve("notes.txt"), "mine, do not touch");

        Path out = PrivateShareFiles.decrypt(cache.folder(), key, received);

        assertThat(out.getFileName().toString()).isEqualTo("notes (1).txt");
        assertThat(Files.readString(received.resolve("notes.txt"))).isEqualTo("mine, do not touch");
        assertThat(Files.readString(out)).isEqualTo("new content");
    }

    @Test
    void cancellingLeavesNoCacheBehind() throws Exception {
        Path cacheParent = tempDir.resolve("cache");
        int[] calls = {0};

        assertThatThrownBy(() -> PrivateShareFiles.encrypt(folderShare(), cacheParent, key, () -> ++calls[0] > 1))
                .isInstanceOf(IOException.class).hasMessageContaining("Cancelled");

        assertThat(files(cacheParent)).isEmpty();
        try (Stream<Path> left = Files.list(cacheParent)) {
            assertThat(left.toList()).isEmpty();
        }
    }

    private void writeManifest(Path cache, String path, long size) throws IOException {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("size", size);
        List<Object> entries = new ArrayList<>();
        entries.add(entry);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("name", "share");
        manifest.put("single", false);
        manifest.put("files", entries);
        try (OutputStream out = Files.newOutputStream(cache.resolve("00000000.pnx"))) {
            PrivateCipher.encrypt(key, 0, new java.io.ByteArrayInputStream(
                    Json.write(manifest).getBytes(StandardCharsets.UTF_8)), out);
        }
    }
}
