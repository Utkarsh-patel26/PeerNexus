package com.example.jtorrent.support;

import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.TorrentFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/**
 * Builds deterministic content and a matching .torrent file for loopback tests.
 */
public final class TorrentFixture {

    public final byte[] content;
    public final Path torrentPath;
    public final TorrentFile torrent;
    public final int pieceLength;

    private TorrentFixture(byte[] content, Path torrentPath, TorrentFile torrent, int pieceLength) {
        this.content = content;
        this.torrentPath = torrentPath;
        this.torrent = torrent;
        this.pieceLength = pieceLength;
    }

    /**
     * Create {@code pieces} pieces of seeded pseudo-random content and a torrent for it.
     *
     * @param dir         working directory
     * @param pieces      number of pieces
     * @param pieceLength piece size in bytes
     * @param trackerUrl  announce URL placed in the torrent
     * @return the fixture
     */
    public static TorrentFixture create(Path dir, int pieces, int pieceLength, String trackerUrl)
            throws IOException, BencodeException {
        return create(dir, pieces, pieceLength, trackerUrl, 42);
    }

    /**
     * Like {@link #create(Path, int, int, String)} with a chosen content seed, so several different torrents can exist.
     *
     * @param dir         working directory
     * @param pieces      number of pieces
     * @param pieceLength piece size in bytes
     * @param trackerUrl  announce URL placed in the torrent
     * @param seed        seed of the pseudo-random content
     * @return the fixture
     */
    public static TorrentFixture create(Path dir, int pieces, int pieceLength, String trackerUrl, long seed)
            throws IOException, BencodeException {
        byte[] content = new byte[pieces * pieceLength];
        new Random(seed).nextBytes(content);
        Path data = dir.resolve("payload.bin");
        Files.write(data, content);
        Path torrentPath = dir.resolve("payload.torrent");
        new TorrentCreator.Builder()
                .addTracker(trackerUrl)
                .setPieceSize(pieceLength)
                .build()
                .createTorrent(data, torrentPath, null);
        return new TorrentFixture(content, torrentPath, TorrentFile.parse(torrentPath.toFile()),
                pieceLength);
    }

    /**
     * A multi-file torrent: files {@code a.bin}, {@code b.bin}, ... of the given lengths holding seeded pseudo-random
     * content. {@link #content} is the concatenation in torrent order, so piece boundaries fall inside files.
     *
     * @param dir         working directory
     * @param fileLengths length of each file in bytes
     * @param pieceLength piece size in bytes
     * @param trackerUrl  announce URL placed in the torrent
     * @return the fixture
     */
    public static TorrentFixture createMultiFile(Path dir, long[] fileLengths, int pieceLength, String trackerUrl)
            throws IOException, BencodeException {
        return createMultiFile(dir, fileLengths, pieceLength, trackerUrl, "album");
    }

    /** A folder torrent whose root folder has the given name. */
    public static TorrentFixture createMultiFile(Path dir, long[] fileLengths, int pieceLength, String trackerUrl,
            String rootName) throws IOException, BencodeException {
        Path root = Files.createDirectories(dir.resolve(rootName));
        Random random = new Random(7);
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < fileLengths.length; i++) {
            byte[] part = new byte[(int) fileLengths[i]];
            random.nextBytes(part);
            Files.write(root.resolve((char) ('a' + i) + ".bin"), part);
            all.write(part);
        }
        Path torrentPath = dir.resolve("album.torrent");
        new TorrentCreator.Builder()
                .addTracker(trackerUrl)
                .setPieceSize(pieceLength)
                .build()
                .createTorrent(root, torrentPath, null);
        return new TorrentFixture(all.toByteArray(), torrentPath, TorrentFile.parse(torrentPath.toFile()),
                pieceLength);
    }

    /**
     * A torrent made from a folder that already exists; {@link #content} is the folder's files in torrent order.
     *
     * @param dir         where the .torrent goes
     * @param folder      the folder to share
     * @param pieceLength piece size in bytes
     * @param trackerUrl  announce URL placed in the torrent
     * @return the fixture
     */
    public static TorrentFixture fromFolder(Path dir, Path folder, int pieceLength, String trackerUrl)
            throws IOException, BencodeException {
        Path torrentPath = dir.resolve("folder.torrent");
        new TorrentCreator.Builder()
                .addTracker(trackerUrl)
                .setPieceSize(pieceLength)
                .build()
                .createTorrent(folder, torrentPath, null);
        TorrentFile torrent = TorrentFile.parse(torrentPath.toFile());
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        for (com.example.jtorrent.parser.FileEntry entry : torrent.files()) {
            Path file = folder;
            for (String part : entry.pathComponents()) {
                file = file.resolve(part);
            }
            all.write(Files.readAllBytes(file));
        }
        return new TorrentFixture(all.toByteArray(), torrentPath, torrent, pieceLength);
    }

    /** A port that is free for TCP and UDP right now and was not handed out before in this run. */
    public static int freePort() throws IOException {
        return FreePorts.next();
    }
}
