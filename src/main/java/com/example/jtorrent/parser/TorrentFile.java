package com.example.jtorrent.parser;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Parsed .torrent file.
 */
public class TorrentFile {

  /** Why a torrent or magnet link without v1 hashes is refused. */
  public static final String V2_ONLY = "This is a BitTorrent v2-only torrent, which PeerNexus cannot download. "
      + "Ask for a v1 or hybrid version.";
  private static final int MAX_TREE_DEPTH = 100;

  private final Map<String, Object> rootDict;
  private final Map<String, Object> infoDict;
  private final byte[] infoHash;
  private byte[] infoBytes;
  private java.util.Map<String, String> pathMapping = java.util.Map.of();
  private final String name;
  private final byte[] nameRaw;
  private final long totalLength;
  private final int pieceLength;
  private final PieceHashes pieces;
  private final String hashHex;
  private final List<FileEntry> files;
  private final URI primaryAnnounce;
  private final List<URI> announceList;

  private TorrentFile(
      Map<String, Object> rootDict,
      Map<String, Object> infoDict,
      byte[] infoHash,
      String name,
      byte[] nameRaw,
      long totalLength,
      int pieceLength,
      PieceHashes pieces,
      List<FileEntry> files,
      URI primaryAnnounce,
      List<URI> announceList) {
    this.rootDict = rootDict;
    this.infoDict = infoDict;
    this.infoHash = infoHash;
    this.hashHex = java.util.HexFormat.of().formatHex(infoHash);
    this.name = name;
    this.nameRaw = nameRaw;
    this.totalLength = totalLength;
    this.pieceLength = pieceLength;
    this.pieces = pieces;
    this.files = files;
    this.primaryAnnounce = primaryAnnounce;
    this.announceList = announceList;
  }

  /**
   * Parse a .torrent file.
   *
   * @param torrentFile the file to parse
   * @return parsed TorrentFile object
   * @throws IOException      if reading fails
   * @throws BencodeException if parsing fails
   */
  public static TorrentFile parse(File torrentFile) throws IOException, BencodeException {
    byte[] data = Files.readAllBytes(torrentFile.toPath());
    return parse(data);
  }

  /**
   * Parse .torrent data from bytes.
   *
   * @param data the bencode data
   * @return parsed TorrentFile object
   * @throws BencodeException if parsing fails
   */
  @SuppressWarnings("unchecked")
  public static TorrentFile parse(byte[] data) throws BencodeException {
    return parse(data, PathSanitizer.TargetOs.current());
  }

  /**
   * Parse .torrent data for a target system.
   *
   * @param data the bencode data
   * @param os the system the files will be written on
   * @return parsed TorrentFile object
   * @throws BencodeException if parsing fails or a file path is unsafe
   */
  @SuppressWarnings("unchecked")
  public static TorrentFile parse(byte[] data, PathSanitizer.TargetOs os) throws BencodeException {
    var parsed = new BencodeParser(data).parseDictionaryWithValue("info");
    Map<String, Object> rootDict = parsed.values();
    if (!(rootDict.get("info") instanceof Map)) {
      throw new BencodeException("'info' must be a dictionary");
    }

    // Extract announce
    URI primaryAnnounce = null;
    if (rootDict.containsKey("announce")) {
      byte[] announceBytes = (byte[]) rootDict.get("announce");
      String announceStr = new String(announceBytes, StandardCharsets.UTF_8);
      try {
        primaryAnnounce = new URI(announceStr);
      } catch (URISyntaxException e) {
        // Keep as null if invalid
      }
    }

    // Extract announce-list
    List<URI> announceList = new ArrayList<>();
    if (rootDict.containsKey("announce-list")) {
      List<Object> tiers = (List<Object>) rootDict.get("announce-list");
      for (Object tierObj : tiers) {
        List<Object> tier = (List<Object>) tierObj;
        for (Object urlObj : tier) {
          byte[] urlBytes = (byte[]) urlObj;
          String urlStr = new String(urlBytes, StandardCharsets.UTF_8);
          try {
            announceList.add(new URI(urlStr));
          } catch (URISyntaxException e) {
            // Skip invalid URIs
          }
        }
      }
    }
    if (announceList.isEmpty() && primaryAnnounce != null) {
      announceList.add(primaryAnnounce);
    }

    return fromInfo(rootDict, parsed.encodedValue(), os, primaryAnnounce, announceList);
  }

  /**
   * Parse raw info dictionary from BEP-9 metadata exchange.
   * The metadata from peers is just the raw info dictionary bytes,
   * so we need to wrap it properly before parsing.
   *
   * @param infoDictBytes the raw info dictionary bytes
   * @param trackers      list of tracker URIs from the magnet link
   * @return parsed TorrentFile object
   * @throws BencodeException if parsing fails
   */
  @SuppressWarnings("unchecked")
  public static TorrentFile parseInfoDict(byte[] infoDictBytes, List<URI> trackers) throws BencodeException {
    return parseInfoDict(infoDictBytes, trackers, PathSanitizer.TargetOs.current());
  }

  /**
   * Parse raw info dictionary bytes for a target system.
   *
   * @param infoDictBytes the raw info dictionary bytes
   * @param trackers tracker URIs
   * @param os the system the files will be written on
   * @return parsed TorrentFile
   * @throws BencodeException if parsing fails or a file path is unsafe
   */
  @SuppressWarnings("unchecked")
  public static TorrentFile parseInfoDict(byte[] infoDictBytes, List<URI> trackers, PathSanitizer.TargetOs os)
      throws BencodeException {
    // Parse the info dictionary
    BencodeParser infoParser = new BencodeParser(infoDictBytes);
    Object parsedInfo = infoParser.parse();

    if (!(parsedInfo instanceof Map)) {
      throw new BencodeException("Info dictionary must be a dictionary");
    }

    Map<String, Object> infoDict = (Map<String, Object>) parsedInfo;

    // Create a minimal root dictionary with info and trackers
    Map<String, Object> rootDict = new java.util.LinkedHashMap<>();
    rootDict.put("info", infoDict);

    // Add trackers to root dict
    List<URI> announceList = new ArrayList<>(trackers);
    URI primaryAnnounce = announceList.isEmpty() ? null : announceList.get(0);

    if (primaryAnnounce != null) {
      rootDict.put("announce", primaryAnnounce.toString().getBytes(StandardCharsets.UTF_8));
    }

    return fromInfo(rootDict, infoDictBytes.clone(), os, primaryAnnounce, announceList);
  }

  @SuppressWarnings("unchecked")
  private static TorrentFile fromInfo(Map<String, Object> rootDict, byte[] infoBytes, PathSanitizer.TargetOs os,
      URI primaryAnnounce, List<URI> announceList) throws BencodeException {
    Map<String, Object> infoDict = (Map<String, Object>) rootDict.get("info");
    // Extract name
    if (!infoDict.containsKey("name")) {
      throw new BencodeException("Missing 'name' in info dictionary");
    }
    byte[] nameRaw = (byte[]) infoDict.get("name");
    String name = new String(nameRaw, StandardCharsets.UTF_8);

    if (!(infoDict.get("piece length") instanceof Long length) || length <= 0 || length > Integer.MAX_VALUE) {
      throw new BencodeException("Invalid piece length");
    }
    int pieceLength = length.intValue();
    Object version = infoDict.get("meta version");
    if (version != null && !Long.valueOf(2).equals(version)) {
      throw new BencodeException("Unsupported torrent version: " + version);
    }
    if (version != null && !infoDict.containsKey("pieces")) {
      throw new BencodeException(V2_ONLY);
    }
    if (!(infoDict.get("pieces") instanceof byte[] hashes) || hashes.length % 20 != 0) {
      throw new BencodeException("Missing or invalid v1 piece hashes");
    }

    // Extract files and total length
    List<FileEntry> files = new ArrayList<>();
    long totalLength;

    if (infoDict.containsKey("files")) {
      // Multi-file torrent
      List<Object> filesList = (List<Object>) infoDict.get("files");
      totalLength = 0;
      for (Object fileObj : filesList) {
        Map<String, Object> fileMap = (Map<String, Object>) fileObj;
        long fileLength = (Long) fileMap.get("length");
        if (fileLength < 0 || fileLength > Long.MAX_VALUE - totalLength) {
          throw new BencodeException("Invalid combined file length");
        }
        totalLength += fileLength;

        List<Object> pathList = (List<Object>) fileMap.get("path");
        List<String> pathComponents = new ArrayList<>();
        List<byte[]> pathComponentsRaw = new ArrayList<>();
        for (Object pathObj : pathList) {
          byte[] pathBytes = (byte[]) pathObj;
          pathComponentsRaw.add(pathBytes);
          pathComponents.add(new String(pathBytes, StandardCharsets.UTF_8));
        }
        FileEntry entry = new FileEntry(pathComponents, pathComponentsRaw, fileLength);
        files.add(isPadding(fileMap) ? entry.asPadding() : entry);
      }
    } else {
      // Single-file torrent
      if (!infoDict.containsKey("length")) {
        throw new BencodeException("Missing 'length' for single-file torrent");
      }
      totalLength = (Long) infoDict.get("length");
      if (totalLength < 0) {
        throw new BencodeException("Invalid file length");
      }
      List<String> pathComponents = Collections.singletonList(name);
      List<byte[]> pathComponentsRaw = Collections.singletonList(nameRaw);
      files.add(new FileEntry(pathComponents, pathComponentsRaw, totalLength));
    }

    long expected = totalLength == 0 ? 0 : (totalLength - 1) / pieceLength + 1;
    if (hashes.length / 20 != expected) {
      throw new BencodeException("Piece count does not match payload length");
    }

    if (version != null) {
      requireSameFiles(infoDict.get("file tree"), files);
    }

    PathSanitizer.Result safePaths = sanitize(files, os);
    files = withSafePaths(files, safePaths);

    TorrentFile result = new TorrentFile(rootDict, infoDict, computeInfoHash(infoBytes), name, nameRaw,
        totalLength, pieceLength, new PieceHashes(hashes), files, primaryAnnounce, announceList);
    result.infoBytes = infoBytes;
    result.pathMapping = safePaths.changed();
    return result;
  }

  private static boolean isPadding(Map<String, Object> file) {
    return file.get("attr") instanceof byte[] attributes
        && new String(attributes, StandardCharsets.ISO_8859_1).indexOf('p') >= 0;
  }

  /**
   * A hybrid torrent describes its files twice (BEP 52). Peers that use the other description must end up with the same
   * files, so one that disagrees with itself is refused.
   */
  private static void requireSameFiles(Object tree, List<FileEntry> files) throws BencodeException {
    Map<List<String>, Long> described = new java.util.HashMap<>();
    collect(tree, new java.util.ArrayDeque<>(), described);
    int real = 0;
    for (FileEntry file : files) {
      if (file.isPadding()) {
        continue;
      }
      real++;
      if (!Long.valueOf(file.length()).equals(described.get(file.pathComponents()))) {
        throw new BencodeException("Damaged hybrid torrent: its v1 and v2 file lists differ at " + file.path());
      }
    }
    if (real != described.size()) {
      throw new BencodeException("Damaged hybrid torrent: its v1 and v2 file lists differ");
    }
  }

  private static void collect(Object node, java.util.ArrayDeque<String> path, Map<List<String>, Long> found)
      throws BencodeException {
    if (!(node instanceof Map<?, ?> entries) || path.size() > MAX_TREE_DEPTH) {
      throw new BencodeException("Damaged hybrid torrent: invalid v2 file tree");
    }
    for (Map.Entry<?, ?> entry : entries.entrySet()) {
      String name = (String) entry.getKey();
      if (name.isEmpty()) {
        if (path.isEmpty() || !(entry.getValue() instanceof Map<?, ?> file)
            || !(file.get("length") instanceof Long length)) {
          throw new BencodeException("Damaged hybrid torrent: invalid v2 file tree");
        }
        found.put(List.copyOf(path), length);
      } else {
        path.addLast(name);
        collect(entry.getValue(), path, found);
        path.removeLast();
      }
    }
  }

  private static PathSanitizer.Result sanitize(List<FileEntry> files, PathSanitizer.TargetOs os)
      throws BencodeException {
    List<List<String>> paths = new ArrayList<>();
    for (FileEntry file : files) {
      paths.add(file.pathComponents());
    }
    try {
      return PathSanitizer.all(paths, os);
    } catch (UnsafePathException e) {
      throw new BencodeException("The torrent has an unsafe file path: " + e.getMessage());
    }
  }

  private static List<FileEntry> withSafePaths(List<FileEntry> files, PathSanitizer.Result safe) {
    List<FileEntry> out = new ArrayList<>();
    for (int i = 0; i < files.size(); i++) {
      FileEntry file = files.get(i);
      FileEntry stored = new FileEntry(safe.paths().get(i), file.pathComponentsRaw(), file.length(),
          file.pathComponents(), safe.renamedForCollision().contains(i));
      out.add(file.isPadding() ? stored.asPadding() : stored);
    }
    return out;
  }

  /**
   * The files whose names had to change for this system: the name in the torrent and the name on disk.
   *
   * @return original path to stored path, empty if nothing changed
   */
  public java.util.Map<String, String> pathMapping() {
    return pathMapping;
  }

  /**
   * The exact bytes of the info dictionary (what the info hash is the SHA-1 of); peers that ask for the metadata (BEP 9)
   * get these.
   *
   * @return a copy of the bytes
   */
  public byte[] infoBytes() {
    return infoBytes.clone();
  }

  /** A read-only view with its own position for a BEP 9 response. */
  public java.nio.ByteBuffer infoView() {
    return java.nio.ByteBuffer.wrap(infoBytes).asReadOnlyBuffer();
  }

  private static byte[] computeInfoHash(byte[] infoBytes) throws BencodeException {
    try {
      // SHA-1 of the info dictionary is the torrent's identifier (BEP 3), not a security measure. See SECURITY.md.
      MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
      return sha1.digest(infoBytes);
    } catch (NoSuchAlgorithmException e) {
      throw new BencodeException("SHA-1 not available", e);
    }
  }

  /**
   * Get the info dictionary.
   *
   * @return the info dictionary
   */
  public Map<String, Object> infoMap() {
    return infoDict;
  }

  /**
   * Get the 20-byte SHA-1 info hash.
   *
   * @return the info hash
   */
  public byte[] infoHash() {
    return infoHash.clone();
  }

  /**
   * Get the info hash as a hex string.
   *
   * @return hex string representation
   */
  public String infoHashHex() {
    return hashHex;
  }

  /**
   * Get the torrent name.
   *
   * @return the name
   */
  public String name() {
    return name;
  }

  /**
   * Whether the torrent describes a folder of files (as opposed to one file).
   *
   * @return true for a multi-file torrent
   */
  public boolean isMultiFile() {
    return infoDict.containsKey("files");
  }

  /**
   * Get the torrent name as raw bytes.
   *
   * @return raw name bytes
   */
  public byte[] nameRaw() {
    return nameRaw.clone();
  }

  /**
   * Get the total length of all files.
   *
   * @return total length in bytes
   */
  public long totalLength() {
    return totalLength;
  }

  /**
   * Get the piece length.
   *
   * @return piece length in bytes
   */
  public int pieceLength() {
    return pieceLength;
  }

  /**
   * Get the list of piece hashes.
   *
   * @return list of 20-byte piece hashes
   */
  public List<byte[]> pieces() {
    return pieces;
  }

  /** Packed v1 hashes shared with the verifier. */
  public PieceHashes pieceHashes() {
    return pieces;
  }

  /**
   * Get the number of pieces.
   *
   * @return piece count
   */
  public int pieceCount() {
    return pieces.size();
  }

  /**
   * Get the list of files.
   *
   * @return list of file entries
   */
  public List<FileEntry> files() {
    return Collections.unmodifiableList(files);
  }

  /**
   * Check if this is a single-file torrent.
   *
   * @return true if single-file
   */
  public boolean isSingleFile() {
    return !infoDict.containsKey("files");
  }

  /**
   * Check if this is a private torrent.
   * Private torrents should NOT use DHT or PEX for peer discovery.
   *
   * @return true if private flag is set to 1
   */
  public boolean isPrivate() {
    if (infoDict.containsKey("private")) {
      Object privateVal = infoDict.get("private");
      if (privateVal instanceof Long) {
        return ((Long) privateVal) == 1;
      }
    }
    return false;
  }

  /**
   * Get the primary announce URL.
   *
   * @return primary announce URI or null
   */
  public URI primaryAnnounce() {
    return primaryAnnounce;
  }

  /**
   * Get all announce URLs.
   *
   * @return list of announce URIs
   */
  public List<URI> announceList() {
    return Collections.unmodifiableList(announceList);
  }

  /**
   * Get the root dictionary.
   *
   * @return the root dictionary
   */
  public Map<String, Object> rootDict() {
    return rootDict;
  }
}
