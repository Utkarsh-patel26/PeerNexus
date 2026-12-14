package com.example.jtorrent.share;

import com.example.jtorrent.util.Json;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * The files of a private share. The sender writes an encrypted copy of the content into a cache folder with opaque
 * names (a manifest first, then one file per original file); the torrent is made from that folder. The recipient reads
 * the manifest and writes the plaintext, checking every chunk.
 */
public final class PrivateShareFiles {

  private static final int MANIFEST_LIMIT = 16 * 1024 * 1024;
  private static final int MAX_FILES = 100_000;
  private static final SecureRandom RANDOM = new SecureRandom();

  private PrivateShareFiles() {
  }

  /**
   * The encrypted copy.
   *
   * @param folder the cache folder (its name is random and says nothing about the content)
   * @param plainBytes the size of the content
   * @param encryptedBytes the size of the encrypted copy
   * @param files how many files were encrypted (the manifest not counted)
   */
  public record Encrypted(Path folder, long plainBytes, long encryptedBytes, int files) {
  }

  /**
   * A fresh random share key.
   *
   * @return 32 random bytes
   */
  public static byte[] newKey() {
    byte[] key = new byte[PrivateCipher.KEY_LENGTH];
    RANDOM.nextBytes(key);
    return key;
  }

  /**
   * Whether this folder can be the encrypted copy of a share.
   *
   * @param name the name of the torrent
   * @return true for the opaque names made here
   */
  public static boolean looksPrivate(String name) {
    return name != null && name.matches("pnx-[0-9a-f]{32}");
  }

  /**
   * Encrypt a file or folder into a new cache folder.
   *
   * @param root the file or folder to share
   * @param cacheParent where the cache folder is made
   * @param key the share key
   * @param cancelled polled between chunks' files; true stops and removes everything made so far
   * @return what was made
   * @throws IOException if reading or writing fails, or the share is cancelled
   */
  public static Encrypted encrypt(Path root, Path cacheParent, byte[] key, BooleanSupplier cancelled)
      throws IOException {
    List<Path> files = new ArrayList<>();
    boolean single = Files.isRegularFile(root, LinkOption.NOFOLLOW_LINKS);
    if (single) {
      files.add(root);
    } else {
      try (Stream<Path> walk = Files.walk(root)) {
        walk.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).sorted().forEach(files::add);
      }
    }
    if (files.size() > MAX_FILES) {
      throw new IOException("A private share holds at most " + MAX_FILES + " files");
    }
    Path folder = cacheParent.resolve("pnx-" + HexFormat.of().formatHex(randomBytes(16)));
    Files.createDirectories(folder);
    boolean done = false;
    try {
      List<Object> manifestFiles = new ArrayList<>();
      long plain = 0;
      long encrypted = 0;
      for (int i = 0; i < files.size(); i++) {
        if (cancelled.getAsBoolean()) {
          throw new IOException("Cancelled");
        }
        Path file = files.get(i);
        long size = Files.size(file);
        try (InputStream in = Files.newInputStream(file);
            OutputStream out = Files.newOutputStream(folder.resolve(fileName(i + 1)))) {
          PrivateCipher.encrypt(key, i + 1, in, out);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", single ? file.getFileName().toString() : relative(root, file));
        entry.put("size", size);
        manifestFiles.add(entry);
        plain += size;
        encrypted += PrivateCipher.encryptedLength(size);
      }
      Map<String, Object> manifest = new LinkedHashMap<>();
      manifest.put("name", root.getFileName().toString());
      manifest.put("single", single);
      manifest.put("files", manifestFiles);
      byte[] json = Json.write(manifest).getBytes(StandardCharsets.UTF_8);
      try (OutputStream out = Files.newOutputStream(folder.resolve(fileName(0)))) {
        PrivateCipher.encrypt(key, 0, new ByteArrayInputStream(json), out);
      }
      encrypted += PrivateCipher.encryptedLength(json.length);
      done = true;
      return new Encrypted(folder, plain, encrypted, files.size());
    } finally {
      if (!done) {
        deleteTree(folder);
      }
    }
  }

  private static byte[] randomBytes(int length) {
    byte[] bytes = new byte[length];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  /**
   * The file of a share that is stored under this number.
   *
   * @param number 0 is the manifest, 1 the first file
   * @return the name of the stored file
   */
  public static String storedName(int number) {
    return fileName(number);
  }

  /** A file of the share as the manifest lists it. */
  public record Entry(String path, long size) {
  }

  /**
   * The files a decrypted manifest lists, in order (the first is file number 1).
   *
   * @param manifestJson the decrypted manifest
   * @return the entries
   * @throws IOException if the manifest cannot be read or lists something that is not acceptable
   */
  public static List<Entry> entriesOf(byte[] manifestJson) throws IOException {
    Object parsed;
    try {
      parsed = Json.parse(new String(manifestJson, StandardCharsets.UTF_8));
    } catch (RuntimeException e) {
      throw new PrivateCipher.AuthenticationException("The share's manifest is not readable");
    }
    if (!(parsed instanceof Map<?, ?> map) || !(map.get("files") instanceof List<?> files) || files.size() > MAX_FILES) {
      throw new IOException("The share's file list is not acceptable");
    }
    List<Entry> entries = new ArrayList<>();
    for (Object item : files) {
      if (!(item instanceof Map<?, ?> entry) || !(entry.get("size") instanceof Number size) || size.longValue() < 0) {
        throw new IOException("The share's file list is not acceptable");
      }
      entries.add(new Entry(String.valueOf(entry.get("path")), size.longValue()));
    }
    return entries;
  }

  private static String fileName(int number) {
    return String.format("%08d.pnx", number);
  }

  private static String relative(Path root, Path file) {
    StringBuilder text = new StringBuilder();
    for (Path part : root.relativize(file)) {
      if (!text.isEmpty()) {
        text.append('/');
      }
      text.append(part);
    }
    return text.toString();
  }

  /**
   * The size of the encrypted copy of a file or folder, to warn about disk space before it is made.
   *
   * @param root the file or folder
   * @return an upper bound of the bytes the copy needs
   * @throws IOException if the folder cannot be read
   */
  public static long estimate(Path root) throws IOException {
    if (Files.isRegularFile(root)) {
      return PrivateCipher.encryptedLength(Files.size(root));
    }
    long total = 0;
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path path : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
        total += PrivateCipher.encryptedLength(Files.size(path));
      }
    }
    return total + 4096;
  }

  /**
   * Decrypt a downloaded private share.
   *
   * @param downloaded the folder the torrent was saved in
   * @param key the share key from the link
   * @param targetParent where the plaintext goes; a folder or file named as the sender named it is made inside
   * @return the file or folder made
   * @throws PrivateCipher.AuthenticationException if the key is wrong or anything was changed
   * @throws IOException if reading or writing fails or the manifest is not acceptable
   */
  public static Path decrypt(Path downloaded, byte[] key, Path targetParent) throws IOException {
    Map<String, Object> manifest = readManifest(downloaded, key);
    String name = safeName(String.valueOf(manifest.get("name")));
    boolean single = Boolean.TRUE.equals(manifest.get("single"));
    if (!(manifest.get("files") instanceof List<?> entries) || entries.size() > MAX_FILES) {
      throw new IOException("The share's file list is not acceptable");
    }
    Files.createDirectories(targetParent);
    Path target = uniqueIn(targetParent, name);
    Path work = targetParent.resolve(".pnx-" + HexFormat.of().formatHex(randomBytes(8)) + ".part");
    boolean done = false;
    try {
      Files.createDirectories(work);
      Path madeRoot = single ? work : work.resolve(name);
      Files.createDirectories(madeRoot);
      for (int i = 0; i < entries.size(); i++) {
        if (!(entries.get(i) instanceof Map<?, ?> entry) || !(entry.get("size") instanceof Number sizeNumber)) {
          throw new IOException("The share's file list is not acceptable");
        }
        long size = sizeNumber.longValue();
        Path encrypted = downloaded.resolve(fileName(i + 1));
        if (size < 0 || !Files.isRegularFile(encrypted) || Files.size(encrypted) != PrivateCipher.encryptedLength(size)) {
          throw new PrivateCipher.AuthenticationException("A file of the share is missing or has the wrong size");
        }
        Path out = single ? madeRoot.resolve(name) : madeRoot.resolve(safeRelative(String.valueOf(entry.get("path"))));
        Files.createDirectories(out.getParent());
        try (InputStream in = Files.newInputStream(encrypted);
            OutputStream sink = Files.newOutputStream(out)) {
          PrivateCipher.decrypt(key, i + 1, in, sink);
        } catch (PrivateCipher.AuthenticationException e) {
          throw new PrivateCipher.AuthenticationException(e.getMessage(), e.chunk(), i + 1);
        }
      }
      Files.move(single ? madeRoot.resolve(name) : madeRoot, target, StandardCopyOption.ATOMIC_MOVE);
      done = true;
      return target;
    } finally {
      deleteTree(work);
      if (!done) {
        deleteTree(target);
      }
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> readManifest(Path downloaded, byte[] key) throws IOException {
    Path file = downloaded.resolve(fileName(0));
    if (!Files.isRegularFile(file)) {
      throw new IOException("This is not a private share: its manifest is missing");
    }
    if (Files.size(file) > MANIFEST_LIMIT) {
      throw new IOException("The share's manifest is too large");
    }
    ByteArrayOutputStream plain = new ByteArrayOutputStream();
    try (InputStream in = Files.newInputStream(file)) {
      PrivateCipher.decrypt(key, 0, in, plain);
    } catch (PrivateCipher.AuthenticationException e) {
      throw new PrivateCipher.AuthenticationException(e.getMessage(), e.chunk(), 0);
    }
    Object parsed;
    try {
      parsed = Json.parse(plain.toString(StandardCharsets.UTF_8));
    } catch (RuntimeException e) {
      throw new PrivateCipher.AuthenticationException("The share's manifest is not readable");
    }
    if (!(parsed instanceof Map<?, ?> map)) {
      throw new PrivateCipher.AuthenticationException("The share's manifest is not readable");
    }
    return (Map<String, Object>) map;
  }

  /** A name from the manifest, which an attacker who holds the key could have chosen: one plain file name only. */
  static String safeName(String name) throws IOException {
    if (name.isBlank() || name.equals(".") || name.equals("..") || name.length() > 255 || hasBadChar(name)) {
      throw new IOException("The share has a name that cannot be used as a file name");
    }
    return name;
  }

  /** A relative path from the manifest: plain segments joined by slashes, nothing that could leave the folder. */
  static Path safeRelative(String path) throws IOException {
    if (path.isBlank() || path.startsWith("/") || path.length() > 4096) {
      throw new IOException("The share holds a path that cannot be used: " + printable(path));
    }
    Path result = null;
    for (String segment : path.split("/", -1)) {
      safeName(segment);
      result = result == null ? Path.of(segment) : result.resolve(segment);
    }
    return result;
  }

  private static boolean hasBadChar(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c < 0x20 || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>'
          || c == '|') {
        return true;
      }
    }
    return false;
  }

  private static String printable(String text) {
    String shortened = text.length() > 60 ? text.substring(0, 60) + "..." : text;
    return shortened.replaceAll("[\\p{Cntrl}]", "?");
  }

  private static Path uniqueIn(Path parent, String name) {
    Path candidate = parent.resolve(name);
    int dot = name.lastIndexOf('.');
    String base = dot > 0 ? name.substring(0, dot) : name;
    String extension = dot > 0 ? name.substring(dot) : "";
    for (int i = 1; Files.exists(candidate, LinkOption.NOFOLLOW_LINKS); i++) {
      candidate = parent.resolve(base + " (" + i + ")" + extension);
    }
    return candidate;
  }

  /**
   * Remove a folder and everything in it, trying again for a few seconds while a stopping session still holds its
   * files open.
   *
   * @param path the folder, or null
   * @return true when nothing of it is left
   */
  public static boolean delete(Path path) {
    for (int attempt = 0; attempt < 20; attempt++) {
      deleteTree(path);
      if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
        return true;
      }
      try {
        Thread.sleep(250);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return false;
  }

  private static void deleteTree(Path path) {
    if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try (Stream<Path> walk = Files.walk(path)) {
      walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
        try {
          Files.deleteIfExists(p);
        } catch (IOException e) {
          // best effort: what is left is inside the share's own cache or temporary folder
        }
      });
    } catch (IOException e) {
      // best effort
    }
  }
}
