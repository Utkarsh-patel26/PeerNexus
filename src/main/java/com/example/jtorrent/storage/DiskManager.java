package com.example.jtorrent.storage;

import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.parser.FileEntry;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Disk I/O manager for torrent files.
 */
public class DiskManager implements AutoCloseable {

  private final Path baseDir;
  private final List<FileEntry> files;
  private final int pieceLength;
  private final int pieceCount;
  private final long totalLength;
  /** How many files of one torrent are held open at once; the least recently used one is closed to open another. */
  public static final int DEFAULT_MAX_OPEN_FILES = 128;

  /** An open file and how many threads are using it right now (a file in use is never the one closed). */
  private static final class OpenFile {
    final RandomAccessFile raf;
    final FileChannel channel; // positional reads and writes from direct buffers; closing either closes both
    int users;

    OpenFile(RandomAccessFile raf) {
      this.raf = raf;
      this.channel = raf.getChannel();
    }
  }

  /** Blocks and pieces move through direct buffers (PEERNEXUS_DIRECT_RECEIVE=on turns that on; it is off by default, see PERF_STATUS.md). */
  private static final boolean DIRECT = "on".equalsIgnoreCase(System.getenv("PEERNEXUS_DIRECT_RECEIVE"));
  private static final byte[] ZEROS = new byte[8192];

  // in order of use, the least recently used first; guarded by the monitor of this object
  private final Map<String, OpenFile> openFiles;
  private final int maxOpenFiles;
  private final ReadWriteLock lock = new ReentrantReadWriteLock();
  private final DiskCache cache;
  private volatile boolean closed;

  public DiskManager(
      Path baseDir, List<FileEntry> files, int pieceLength, int pieceCount, long totalLength)
      throws IOException {
    this(baseDir, files, pieceLength, pieceCount, totalLength, null);
  }

  public DiskManager(
      Path baseDir, List<FileEntry> files, int pieceLength, int pieceCount, long totalLength,
      DiskCache cache)
      throws IOException {
    this(baseDir, files, pieceLength, pieceCount, totalLength, cache, DEFAULT_MAX_OPEN_FILES);
  }

  public DiskManager(
      Path baseDir, List<FileEntry> files, int pieceLength, int pieceCount, long totalLength,
      DiskCache cache, int maxOpenFiles)
      throws IOException {
    this.maxOpenFiles = Math.max(1, maxOpenFiles);
    this.baseDir = baseDir;
    this.files = files;
    this.pieceLength = pieceLength;
    this.pieceCount = pieceCount;
    this.totalLength = totalLength;
    this.openFiles = new java.util.LinkedHashMap<>(16, 0.75f, true);
    this.cache = cache;

    // Create base directory
    Files.createDirectories(baseDir);

    // Pre-create all file paths (but don't allocate space)
    for (FileEntry file : files) {
      Path filePath = baseDir.resolve(file.path());
      Files.createDirectories(filePath.getParent());
      if (file.length() == 0 && !Files.exists(filePath)) {
        // no piece ever covers an empty file, so nothing else would create it
        Files.createFile(filePath);
      }
    }
  }

  /**
   * Give the wanted files their full length before anything is written (a sparse file where the file system supports
   * holes), so a disk that is too small is found at the start and not half way. Bytes already there are kept and a
   * longer file is never cut.
   *
   * @param wanted which files to make
   * @throws IOException if a file cannot be extended
   */
  public void preallocate(java.util.function.Predicate<FileEntry> wanted) throws IOException {
    lock.writeLock().lock();
    try {
      for (FileEntry file : files) {
        if (file.length() == 0 || !wanted.test(file)) {
          continue;
        }
        Path target = locate(file);
        Files.createDirectories(target.getParent());
        // SPARSE: on NTFS a plain setLength makes the first write near the end zero-fill everything before it,
        // which stalls a download whose pieces arrive in random order
        try (java.nio.channels.SeekableByteChannel channel = Files.newByteChannel(target,
            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE,
            java.nio.file.StandardOpenOption.SPARSE)) {
          if (channel.size() < file.length()) {
            channel.position(file.length() - 1);
            channel.write(java.nio.ByteBuffer.wrap(new byte[1]));
          }
        } catch (IOException e) {
          throw new IOException("Could not reserve " + file.length() + " bytes for " + file.path() + ": "
              + e.getMessage(), e);
        }
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  public void writeBlock(int pieceIndex, int offset, byte[] data) throws IOException {
    writeBlock(pieceIndex, offset, data, 0, data.length);
  }

  /**
   * Write part of an array to a block, without copying it first.
   *
   * @param pieceIndex the piece index
   * @param offset the offset within the piece
   * @param data the array that holds the block
   * @param dataOffset where the block starts in the array
   * @param length how many bytes the block has
   * @throws IOException if the write fails
   */
  public void writeBlock(int pieceIndex, int offset, byte[] data, int dataOffset, int length) throws IOException {
    long waitStart = System.nanoTime();
    lock.writeLock().lock();
    long writeStart = System.nanoTime();
    try {
      long globalOffset = (long) pieceIndex * pieceLength + offset;
      writeAtGlobalOffset(globalOffset, data, dataOffset, length);
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DISK_WRITES);
      com.example.jtorrent.perf.Timeline.shared().diskWrite(writeStart - waitStart, System.nanoTime() - writeStart);

      // Invalidate cache for this piece since it's being modified
      if (cache != null) {
        cache.remove(pieceIndex);
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  /**
   * Write a block that sits in a buffer, from that buffer: no array is made. The bytes from the buffer's position to its
   * limit are written; the position is not changed.
   *
   * @param pieceIndex the piece index
   * @param offset the offset within the piece
   * @param block the block (a direct buffer is written without any copy)
   * @throws IOException if the write fails
   */
  public void writeBlock(int pieceIndex, int offset, ByteBuffer block) throws IOException {
    if (!DIRECT) {
      byte[] copy = new byte[block.remaining()];
      block.duplicate().get(copy);
      writeBlock(pieceIndex, offset, copy, 0, copy.length);
      return;
    }
    long waitStart = System.nanoTime();
    lock.writeLock().lock();
    long writeStart = System.nanoTime();
    try {
      long globalOffset = (long) pieceIndex * pieceLength + offset;
      writeAtGlobalOffset(globalOffset, block.duplicate());
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DISK_WRITES);
      com.example.jtorrent.perf.Timeline.shared().diskWrite(writeStart - waitStart, System.nanoTime() - writeStart);
      if (cache != null) {
        cache.remove(pieceIndex);
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  /** Writes the buffer's remaining bytes at a global offset, over as many files as they cover. */
  private void writeAtGlobalOffset(long globalOffset, ByteBuffer data) throws IOException {
    long currentGlobalOffset = globalOffset;
    long fileStartOffset = 0;
    for (FileEntry file : files) {
      long fileEndOffset = fileStartOffset + file.length();
      if (currentGlobalOffset < fileEndOffset && data.hasRemaining()) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToWrite = (int) Math.min(data.remaining(), fileEndOffset - currentGlobalOffset);
        int end = data.position() + bytesToWrite;
        int savedLimit = data.limit();
        data.limit(end);
        for (int attempt = 0;; attempt++) {
          OpenFile open = acquire(file);
          try {
            long position = offsetInFile;
            while (data.hasRemaining()) {
              position += open.channel.write(data, position);
            }
            break;
          } catch (ClosedChannelException e) {
            // the file was closed under us by an interrupted thread: once more on a fresh one, unless we are the one
            if (attempt > 0 || Thread.currentThread().isInterrupted() || closed) {
              throw e;
            }
            data.position(end - bytesToWrite);
          } finally {
            release(open);
          }
        }
        data.limit(savedLimit);
        currentGlobalOffset += bytesToWrite;
      }
      fileStartOffset = fileEndOffset;
      if (!data.hasRemaining()) {
        break;
      }
    }
    if (data.hasRemaining()) {
      throw new IOException("Write extends beyond total file length");
    }
  }

  /**
   * Read a piece from disk.
   *
   * @param pieceIndex the piece index
   * @param length     the piece length
   * @return the piece data
   * @throws IOException if read fails
   */
  public byte[] readPiece(int pieceIndex, int length) throws IOException {
    // Try cache first
    if (cache != null) {
      byte[] cachedData = cache.get(pieceIndex);
      if (cachedData != null) {
        return cachedData;
      }
    }

    // Read from disk
    lock.readLock().lock();
    try {
      long globalOffset = (long) pieceIndex * pieceLength;
      byte[] data = readAtGlobalOffset(globalOffset, length);

      // Cache the data
      if (cache != null && data != null) {
        cache.put(pieceIndex, data);
      }

      return data;
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Size of the pieces of data hashed at a time: small enough to stay in the processor's cache. */
  private static final int DIGEST_CHUNK = 256 * 1024;

  /** Buffers not in use; at most this many are kept, so a hundred reader threads do not each keep a quarter of a megabyte. */
  private static final int DIGEST_BUFFERS_KEPT = 4;

  /** The arrays of the way it was done before direct buffers (what runs unless PEERNEXUS_DIRECT_RECEIVE=on). */
  private static final java.util.concurrent.ConcurrentLinkedQueue<byte[]> ARRAY_BUFFERS =
      new java.util.concurrent.ConcurrentLinkedQueue<>();
  private static final java.util.concurrent.ConcurrentLinkedQueue<ByteBuffer> DIGEST_BUFFERS =
      new java.util.concurrent.ConcurrentLinkedQueue<>();
  private static final java.util.concurrent.atomic.AtomicInteger DIGEST_BUFFERS_FREE =
      new java.util.concurrent.atomic.AtomicInteger();

  private static ByteBuffer borrowDigestBuffer() {
    ByteBuffer buffer = DIGEST_BUFFERS.poll();
    if (buffer == null) {
      return ByteBuffer.allocateDirect(DIGEST_CHUNK);
    }
    DIGEST_BUFFERS_FREE.decrementAndGet();
    return buffer;
  }

  private static void returnDigestBuffer(ByteBuffer buffer) {
    if (DIGEST_BUFFERS_FREE.incrementAndGet() <= DIGEST_BUFFERS_KEPT) {
      DIGEST_BUFFERS.add(buffer);
    } else {
      DIGEST_BUFFERS_FREE.decrementAndGet();
    }
  }

  /**
   * The SHA-1 of a piece, hashed as it is read in chunks of 256 KiB into a buffer borrowed from a small set: no array the size of
   * the piece is made for every piece (a few MiB each, which the collector would have to copy and the system to zero),
   * and the data is hashed while it is still in the processor's cache. A piece that is in the cache is hashed from there.
   *
   * @param pieceIndex the piece index
   * @param length the length of the piece
   * @return the 20-byte SHA-1
   * @throws IOException if the read fails
   */
  public byte[] pieceDigest(int pieceIndex, int length) throws IOException {
    java.security.MessageDigest digest;
    try {
      // SHA-1 piece hashes are what BEP 3 defines; they detect corrupt or wrong data, they are not a
      // security measure. See SECURITY.md.
      digest = java.security.MessageDigest.getInstance("SHA-1");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-1 is not available", e);
    }
    if (cache != null) {
      byte[] cached = cache.get(pieceIndex);
      if (cached != null) {
        return digest.digest(cached);
      }
    }
    if (!DIRECT) {
      return pieceDigestThroughArrays(digest, pieceIndex, length);
    }
    ByteBuffer chunk = borrowDigestBuffer();
    lock.readLock().lock();
    try {
      long globalOffset = (long) pieceIndex * pieceLength;
      int done = 0;
      while (done < length) {
        int n = Math.min(chunk.capacity(), length - done);
        readAtGlobalOffset(globalOffset + done, chunk, n);
        digest.update(chunk); // from the buffer the file was read into
        done += n;
      }
    } finally {
      lock.readLock().unlock();
      returnDigestBuffer(chunk);
    }
    return digest.digest();
  }

  private byte[] pieceDigestThroughArrays(java.security.MessageDigest digest, int pieceIndex, int length)
      throws IOException {
    byte[] chunk = ARRAY_BUFFERS.poll();
    if (chunk == null) {
      chunk = new byte[DIGEST_CHUNK];
    }
    lock.readLock().lock();
    try {
      long globalOffset = (long) pieceIndex * pieceLength;
      int done = 0;
      while (done < length) {
        int n = Math.min(chunk.length, length - done);
        readAtGlobalOffset(globalOffset + done, chunk, 0, n);
        digest.update(chunk, 0, n);
        done += n;
      }
    } finally {
      lock.readLock().unlock();
      if (ARRAY_BUFFERS.size() < DIGEST_BUFFERS_KEPT) {
        ARRAY_BUFFERS.add(chunk);
      }
    }
    return digest.digest();
  }

  /**
   * Fills the buffer (cleared, with the limit at {@code length}) from the torrent's bytes at the global offset, from the
   * files' channels at positions, and flips it for reading. What is not written yet counts as zeros.
   */
  private void readAtGlobalOffset(long globalOffset, ByteBuffer dst, int length) throws IOException {
    dst.clear().limit(length);
    long currentGlobalOffset = globalOffset;
    long fileStartOffset = 0;
    for (FileEntry file : files) {
      long fileEndOffset = fileStartOffset + file.length();
      if (currentGlobalOffset < fileEndOffset && dst.hasRemaining()) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToRead = (int) Math.min(dst.remaining(), fileEndOffset - currentGlobalOffset);
        int end = dst.position() + bytesToRead;
        int from = dst.position();
        for (int attempt = 0;; attempt++) {
          OpenFile open = acquire(file);
          try {
            dst.position(from).limit(end);
            long position = offsetInFile;
            while (dst.hasRemaining()) {
              int n = open.channel.read(dst, position);
              if (n < 0) {
                break; // past the end of what is written so far
              }
              position += n;
            }
            break;
          } catch (ClosedChannelException e) {
            if (attempt > 0 || Thread.currentThread().isInterrupted() || closed) {
              throw e;
            }
          } finally {
            release(open);
          }
        }
        while (dst.position() < end) {
          dst.put(ZEROS, 0, Math.min(ZEROS.length, end - dst.position()));
        }
        dst.limit(length);
        currentGlobalOffset += bytesToRead;
      }
      fileStartOffset = fileEndOffset;
      if (!dst.hasRemaining()) {
        break;
      }
    }
    while (dst.hasRemaining()) {
      dst.put(ZEROS, 0, Math.min(ZEROS.length, dst.remaining())); // past the last file: zeros
    }
    dst.flip();
  }

  /**
   * Read a block from disk.
   *
   * @param pieceIndex the piece index
   * @param offset     offset within the piece
   * @param length     the block length
   * @return the block data
   * @throws IOException if read fails
   */
  public byte[] readBlock(int pieceIndex, int offset, int length) throws IOException {
    lock.readLock().lock();
    try {
      long globalOffset = (long) pieceIndex * pieceLength + offset;
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DISK_READS);
      return readAtGlobalOffset(globalOffset, length);
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Write data at a global byte offset (spans multiple files if needed).
   *
   * @param globalOffset the global byte offset
   * @param data         the data to write
   * @throws IOException if write fails
   */
  private void writeAtGlobalOffset(long globalOffset, byte[] data, int start, int length) throws IOException {
    int dataOffset = start;
    int remaining = length;
    long currentGlobalOffset = globalOffset;

    long fileStartOffset = 0;
    for (FileEntry file : files) {
      long fileEndOffset = fileStartOffset + file.length();

      // Check if current position is in this file
      if (currentGlobalOffset < fileEndOffset && remaining > 0) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToWrite = (int) Math.min(remaining, fileEndOffset - currentGlobalOffset);

        OpenFile open = acquire(file);
        try {
          open.raf.seek(offsetInFile);
          open.raf.write(data, dataOffset, bytesToWrite);
        } finally {
          release(open);
        }

        dataOffset += bytesToWrite;
        remaining -= bytesToWrite;
        currentGlobalOffset += bytesToWrite;
      }

      fileStartOffset = fileEndOffset;

      if (remaining <= 0) {
        break;
      }
    }

    if (remaining > 0) {
      throw new IOException("Write extends beyond total file length");
    }
  }

  /**
   * Read data from a global byte offset (spans multiple files if needed).
   *
   * @param globalOffset the global byte offset
   * @param length       the number of bytes to read
   * @return the data read
   * @throws IOException if read fails
   */
  private byte[] readAtGlobalOffset(long globalOffset, int length) throws IOException {
    byte[] result = new byte[length];
    readAtGlobalOffset(globalOffset, result, 0, length);
    return result;
  }

  /** Fills {@code result[from, from + length)} from the torrent's bytes at the global offset (zeros where not written). */
  private void readAtGlobalOffset(long globalOffset, byte[] result, int from, int length) throws IOException {
    int resultOffset = from;
    int remaining = length;
    long currentGlobalOffset = globalOffset;

    long fileStartOffset = 0;
    for (FileEntry file : files) {
      long fileEndOffset = fileStartOffset + file.length();

      // Check if current position is in this file
      if (currentGlobalOffset < fileEndOffset && remaining > 0) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToRead = (int) Math.min(remaining, fileEndOffset - currentGlobalOffset);

        OpenFile open = acquire(file);
        RandomAccessFile raf = open.raf;
        // readers share the file under the read lock: the seek and the read must not be split by another upload
        // thread's seek (a positional channel read would do, but an interrupted reader closes a channel for all)
        int bytesRead = 0;
        try {
          synchronized (raf) {
            raf.seek(offsetInFile);
            while (bytesRead < bytesToRead) {
              int n = raf.read(result, resultOffset + bytesRead, bytesToRead - bytesRead);
              if (n < 0) {
                break; // past the end of what is written so far
              }
              bytesRead += n;
            }
          }
        } finally {
          release(open);
        }

        if (bytesRead < bytesToRead) {
          // File may not have all data yet, fill remainder with zeros
          for (int i = resultOffset + bytesRead; i < resultOffset + bytesToRead; i++) {
            result[i] = 0;
          }
        }

        resultOffset += bytesToRead;
        remaining -= bytesToRead;
        currentGlobalOffset += bytesToRead;
      }

      fileStartOffset = fileEndOffset;

      if (remaining <= 0) {
        break;
      }
    }

    if (remaining > 0) {
      java.util.Arrays.fill(result, resultOffset, resultOffset + remaining, (byte) 0); // past the last file: zeros
    }
  }

  /**
   * Get or open a RandomAccessFile for a file entry.
   *
   * @param file the file entry
   * @return the RandomAccessFile
   * @throws IOException if open fails
   */
  private synchronized OpenFile acquire(FileEntry file) throws IOException {
    if (closed) {
      throw new IOException("The disk manager is closed: " + file.path());
    }
    String pathKey = file.path();
    OpenFile open = openFiles.get(pathKey);
    if (open != null && !open.channel.isOpen()) {
      // a thread that was interrupted in the middle of a channel operation closed the file for everyone: open it again
      openFiles.remove(pathKey);
      try {
        open.raf.close();
      } catch (IOException ignored) {
        // already closed
      }
      open = null;
    }
    if (open == null) {
      Path filePath = locate(file);
      open = new OpenFile(new RandomAccessFile(filePath.toFile(), "rw"));
      openFiles.put(pathKey, open);
      open.users++; // before the others are closed: the file just opened is in use, so it is not the one closed
      closeLeastRecentlyUsed();
    } else {
      open.users++;
    }
    return open;
  }

  private synchronized void release(OpenFile open) {
    open.users--;
  }

  /** Close files, the one used longest ago first, until no more than the limit are open (files in use stay). */
  private void closeLeastRecentlyUsed() {
    java.util.Iterator<OpenFile> oldest = openFiles.values().iterator();
    while (openFiles.size() > maxOpenFiles && oldest.hasNext()) {
      OpenFile candidate = oldest.next();
      if (candidate.users == 0) {
        try {
          candidate.raf.close();
        } catch (IOException e) {
          // nothing more can be done with a file that does not close
        }
        oldest.remove();
      }
    }
  }

  /** How many files are open now (for tests). */
  synchronized int openFileCount() {
    return openFiles.size();
  }

  /**
   * Where a file is: under the name made safe for this system, or, if only a file with the name the torrent gives
   * exists (content that was shared as it is), under that name. Never outside the base directory.
   */
  private Path locate(FileEntry file) {
    Path safe = baseDir.resolve(file.path());
    if (Files.exists(safe) || file.originalPath().equals(file.path())) {
      return safe;
    }
    try {
      Path original = baseDir.resolve(file.originalPath()).normalize();
      if (original.startsWith(baseDir.normalize()) && Files.exists(original)) {
        return original;
      }
    } catch (java.nio.file.InvalidPathException e) {
      // a name this system cannot even express: only the safe name can be it
    }
    return safe;
  }

  /**
   * Get the actual length of a piece.
   *
   * @param pieceIndex the piece index
   * @return piece length
   */
  private int getPieceLength(int pieceIndex) {
    if (pieceIndex == pieceCount - 1) {
      long remaining = totalLength - ((long) pieceIndex * pieceLength);
      return (int) remaining;
    }
    return pieceLength;
  }

  /**
   * Get total length.
   *
   * @return total length in bytes
   */
  public long getTotalLength() {
    return totalLength;
  }

  @Override
  public void close() throws IOException {
    lock.writeLock().lock();
    try {
      synchronized (this) {
        for (OpenFile open : openFiles.values()) {
          try {
            open.raf.close();
          } catch (IOException e) {
            // Ignore close errors
          }
        }
        openFiles.clear();
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  /**
   * Close every file and refuse all further access. A session that stopped uses this, so a worker that is still
   * finishing a block cannot quietly reopen a file and keep it locked.
   *
   * @throws IOException never in practice; kept for symmetry with {@link #close()}
   */
  public void closeForGood() throws IOException {
    lock.writeLock().lock();
    try {
      closed = true;
      close();
    } finally {
      lock.writeLock().unlock();
    }
  }

  /** Allow access again after {@link #closeForGood()}, for a check the user asked for on a stopped session. */
  public void reopen() {
    closed = false;
  }
}
