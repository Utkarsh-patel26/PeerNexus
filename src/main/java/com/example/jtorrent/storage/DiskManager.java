package com.example.jtorrent.storage;

import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.parser.FileEntry;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Disk I/O manager for torrent files.
 */
public class DiskManager implements AutoCloseable {

  private final Path baseDir;
  private final List<FileEntry> files;
  private final long[] fileEnds;
  private final int pieceLength;
  private final int pieceCount;
  private final long totalLength;
  /** How many files of one torrent are held open at once; the least recently used one is closed to open another. */
  public static final int DEFAULT_MAX_OPEN_FILES = 128;

  /** An open file and how many threads are using it right now (a file in use is never the one closed). */
  private static final class OpenFile {
    // opened by the first thread that needs it, under the monitor of this object: opening a file can be slow (a virus
    // scanner looks at it), and only those who want this file wait for it
    volatile RandomAccessFile raf;
    volatile FileChannel channel; // positional reads and writes from direct buffers; closing either closes both
    int users; // guarded by the disk manager's monitor

    void close() {
      RandomAccessFile opened = raf;
      if (opened != null) {
        try {
          opened.close();
        } catch (IOException e) {
          // nothing more can be done with a file that does not close
        }
      }
    }
  }

  /** Blocks and pieces move through direct buffers (PEERNEXUS_DIRECT_RECEIVE=on turns that on; it is off by default). */
  private static final boolean DIRECT = "on".equalsIgnoreCase(System.getenv("PEERNEXUS_DIRECT_RECEIVE"));

  // in order of use, the least recently used first; guarded by the monitor of this object
  private final Map<FileEntry, OpenFile> openFiles;
  private final int maxOpenFiles;
  /**
   * Reads and writes share it, so a piece being hashed does not hold up the blocks of other pieces; only opening the
   * storage and closing it are exclusive. The monitor of an open file keeps each seek with its read or write.
   */
  private final ReadWriteLock lock = new ReentrantReadWriteLock();
  private final java.util.concurrent.atomic.AtomicLong writes = new java.util.concurrent.atomic.AtomicLong();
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
    Files.createDirectories(baseDir);
    this.baseDir = baseDir.toRealPath();
    this.files = List.copyOf(files);
    this.fileEnds = new long[files.size()];
    long end = 0;
    for (int i = 0; i < fileEnds.length; i++) {
      long length = this.files.get(i).length();
      if (length < 0 || length > Long.MAX_VALUE - end) {
        throw new IOException("Invalid file lengths");
      }
      end += length;
      fileEnds[i] = end;
    }
    this.pieceLength = pieceLength;
    this.pieceCount = pieceCount;
    this.totalLength = totalLength;
    this.openFiles = new java.util.LinkedHashMap<>(16, 0.75f, true);
    this.cache = cache;

    // Pre-create all file paths (but don't allocate space)
    Set<Path> prepared = new HashSet<>();
    for (FileEntry file : this.files) {
      if (file.isPadding()) {
        continue; // zeros between files: read as such, never stored
      }
      Path filePath = resolve(file.path());
      Path parent = filePath.getParent();
      if (prepared.add(parent)) {
        prepareDirectory(parent);
      }
      if (file.length() == 0 && !existingFile(filePath)) {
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
    preallocateByIndex(index -> wanted.test(files.get(index)));
  }

  /** Reserve wanted files using the same indices as the priority table. */
  public void preallocateByIndex(java.util.function.IntPredicate wanted) throws IOException {
    lock.writeLock().lock();
    try {
      for (int i = 0; i < files.size(); i++) {
        FileEntry file = files.get(i);
        if (file.length() == 0 || file.isPadding() || !wanted.test(i)) {
          continue;
        }
        Path target = locate(file);
        // SPARSE: on NTFS a plain setLength makes the first write near the end zero-fill everything before it,
        // which stalls a download whose pieces arrive in random order
        try (java.nio.channels.SeekableByteChannel channel = Files.newByteChannel(target,
            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE,
            java.nio.file.StandardOpenOption.SPARSE, LinkOption.NOFOLLOW_LINKS)) {
          if (channel.size() < file.length()) {
            channel.position(file.length() - 1);
            channel.write(java.nio.ByteBuffer.wrap(new byte[1]));
          }
        } catch (IOException e) {
          // AccessDeniedException often supplies only a path as its message.
          String detail = e instanceof java.nio.file.AccessDeniedException
              ? "Permission denied while opening for writing" : e.getMessage();
          throw new IOException("Could not reserve " + file.length() + " bytes for " + file.path() + ": "
              + detail, e);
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
    lock.readLock().lock();
    long writeStart = System.nanoTime();
    try {
      long globalOffset = (long) pieceIndex * pieceLength + offset;
      writeAtGlobalOffset(globalOffset, data, dataOffset, length);
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DISK_WRITES);
      com.example.jtorrent.perf.Timeline.shared().diskWrite(writeStart - waitStart, System.nanoTime() - writeStart);

      forget(pieceIndex);
    } finally {
      lock.readLock().unlock();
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
    if (!block.isDirect()) {
      byte[] copy = new byte[block.remaining()];
      block.duplicate().get(copy);
      writeBlock(pieceIndex, offset, copy, 0, copy.length);
      return;
    }
    long waitStart = System.nanoTime();
    lock.readLock().lock();
    long writeStart = System.nanoTime();
    try {
      long globalOffset = (long) pieceIndex * pieceLength + offset;
      writeAtGlobalOffset(globalOffset, block.duplicate());
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DISK_WRITES);
      com.example.jtorrent.perf.Timeline.shared().diskWrite(writeStart - waitStart, System.nanoTime() - writeStart);
      forget(pieceIndex);
    } finally {
      lock.readLock().unlock();
    }
  }

  /** The piece changed on disk. The count goes up first, so that a reader of the old bytes cannot leave them cached. */
  private void forget(int pieceIndex) {
    if (cache != null) {
      writes.incrementAndGet();
      cache.remove(pieceIndex);
    }
  }

  /** First exclusive end above the offset. Equal ends belong to empty files, which cover no bytes. */
  private int fileAt(long offset) {
    int low = 0;
    int high = fileEnds.length;
    while (low < high) {
      int mid = (low + high) >>> 1;
      if (fileEnds[mid] <= offset) {
        low = mid + 1;
      } else {
        high = mid;
      }
    }
    return low;
  }

  /** Writes the buffer's remaining bytes at a global offset, over as many files as they cover. */
  private void writeAtGlobalOffset(long globalOffset, ByteBuffer data) throws IOException {
    long currentGlobalOffset = globalOffset;
    for (int index = fileAt(globalOffset); index < files.size(); index++) {
      FileEntry file = files.get(index);
      long fileStartOffset = index == 0 ? 0 : fileEnds[index - 1];
      long fileEndOffset = fileEnds[index];
      if (currentGlobalOffset < fileEndOffset && data.hasRemaining()) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToWrite = (int) Math.min(data.remaining(), fileEndOffset - currentGlobalOffset);
        int end = data.position() + bytesToWrite;
        int savedLimit = data.limit();
        data.limit(end);
        if (file.isPadding()) {
          data.position(end);
        }
        for (int attempt = 0; data.hasRemaining(); attempt++) {
          OpenFile open = acquire(file);
          try {
            synchronized (open.raf) { // on Windows a write at a position moves the pointer the readers use
              long position = offsetInFile;
              while (data.hasRemaining()) {
                position += open.channel.write(data, position);
              }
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
      long before = writes.get();
      byte[] data = readAtGlobalOffset(globalOffset, length);

      // Cache the data
      if (cache != null && data != null) {
        cache.put(pieceIndex, data);
        if (writes.get() != before) {
          cache.remove(pieceIndex); // something was written meanwhile: these may be the old bytes
        }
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
   * and the data is hashed while it is still in the processor's cache. Verification always reads the stored payload.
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
        readAtGlobalOffset(globalOffset + done, chunk, 0, n, true);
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
   * files' channels at positions, and flips it for reading. Verification requires the complete span.
   */
  private void readAtGlobalOffset(long globalOffset, ByteBuffer dst, int length) throws IOException {
    dst.clear().limit(length);
    long currentGlobalOffset = globalOffset;
    for (int index = fileAt(globalOffset); index < files.size(); index++) {
      FileEntry file = files.get(index);
      long fileStartOffset = index == 0 ? 0 : fileEnds[index - 1];
      long fileEndOffset = fileEnds[index];
      if (currentGlobalOffset < fileEndOffset && dst.hasRemaining()) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToRead = (int) Math.min(dst.remaining(), fileEndOffset - currentGlobalOffset);
        int end = dst.position() + bytesToRead;
        int from = dst.position();
        if (file.isPadding()) {
          while (dst.position() < end) {
            dst.put((byte) 0);
          }
        }
        for (int attempt = 0; dst.position() < end; attempt++) {
          OpenFile open = acquire(file);
          try {
            dst.position(from).limit(end);
            // On Windows a positional channel read can move and restore the shared file pointer.
            // Coordinate with the seek/read pair used by streams and uploads on this same handle.
            synchronized (open.raf) {
              long position = offsetInFile;
              while (dst.hasRemaining()) {
                int n = open.channel.read(dst, position);
                if (n < 0) {
                  throw new EOFException("Payload ends before the requested bytes in " + file.path());
                }
                position += n;
              }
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
        dst.limit(length);
        currentGlobalOffset += bytesToRead;
      }
      if (!dst.hasRemaining()) {
        break;
      }
    }
    if (dst.hasRemaining()) {
      throw new EOFException("Read ends beyond the torrent payload");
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
   * Read a complete block into a caller-owned span, failing if a file no longer contains the requested bytes.
   *
   * @param pieceIndex the piece index
   * @param offset offset within the piece
   * @param destination array containing space for the block
   * @param start first byte of the block in the destination
   * @param length the block length
   * @throws IOException if the requested bytes cannot be read
   */
  public void readBlockFully(int pieceIndex, int offset, byte[] destination, int start, int length) throws IOException {
    java.util.Objects.checkFromIndexSize(start, length, destination.length);
    lock.readLock().lock();
    try {
      long globalOffset = (long) pieceIndex * pieceLength + offset;
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DISK_READS);
      readAtGlobalOffset(globalOffset, destination, start, length, true);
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

    for (int index = fileAt(globalOffset); index < files.size(); index++) {
      FileEntry file = files.get(index);
      long fileStartOffset = index == 0 ? 0 : fileEnds[index - 1];
      long fileEndOffset = fileEnds[index];

      // Check if current position is in this file
      if (currentGlobalOffset < fileEndOffset && remaining > 0) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToWrite = (int) Math.min(remaining, fileEndOffset - currentGlobalOffset);

        if (!file.isPadding()) {
          OpenFile open = acquire(file);
          try {
            RandomAccessFile raf = open.raf;
            synchronized (raf) {
              raf.seek(offsetInFile);
              raf.write(data, dataOffset, bytesToWrite);
            }
          } finally {
            release(open);
          }
        }

        dataOffset += bytesToWrite;
        remaining -= bytesToWrite;
        currentGlobalOffset += bytesToWrite;
      }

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
    readAtGlobalOffset(globalOffset, result, 0, length, false);
    return result;
  }

  /** Fills a span from the torrent's bytes, with optional zero padding for unwritten data. */
  private void readAtGlobalOffset(long globalOffset, byte[] result, int from, int length, boolean requireComplete)
      throws IOException {
    int resultOffset = from;
    int remaining = length;
    long currentGlobalOffset = globalOffset;

    for (int index = fileAt(globalOffset); index < files.size(); index++) {
      FileEntry file = files.get(index);
      long fileStartOffset = index == 0 ? 0 : fileEnds[index - 1];
      long fileEndOffset = fileEnds[index];

      // Check if current position is in this file
      if (currentGlobalOffset < fileEndOffset && remaining > 0) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToRead = (int) Math.min(remaining, fileEndOffset - currentGlobalOffset);

        if (file.isPadding()) {
          java.util.Arrays.fill(result, resultOffset, resultOffset + bytesToRead, (byte) 0);
          resultOffset += bytesToRead;
          remaining -= bytesToRead;
          currentGlobalOffset += bytesToRead;
          continue;
        }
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
          if (requireComplete) {
            throw new EOFException("Payload ends before the requested bytes in " + file.path());
          }
          java.util.Arrays.fill(result, resultOffset + bytesRead, resultOffset + bytesToRead, (byte) 0);
        }

        resultOffset += bytesToRead;
        remaining -= bytesToRead;
        currentGlobalOffset += bytesToRead;
      }

      if (remaining <= 0) {
        break;
      }
    }

    if (remaining > 0) {
      if (requireComplete) {
        throw new EOFException("Read ends beyond the torrent payload");
      }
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
  private OpenFile acquire(FileEntry file) throws IOException {
    OpenFile open;
    List<OpenFile> unused;
    synchronized (this) {
      if (closed) {
        throw new IOException("The disk manager is closed: " + file.path());
      }
      open = openFiles.computeIfAbsent(file, f -> new OpenFile());
      open.users++; // before the others are let go: a file in use is never the one closed
      unused = leastRecentlyUsed();
    }
    unused.forEach(OpenFile::close);
    boolean ready = false;
    try {
      synchronized (open) {
        // a thread that was interrupted in the middle of a channel operation closed the file for everyone: open it again
        if (open.raf == null || !open.channel.isOpen()) {
          open.close();
          RandomAccessFile raf = new RandomAccessFile(locate(file).toFile(), "rw");
          open.channel = raf.getChannel();
          open.raf = raf;
        }
      }
      ready = true;
      return open;
    } finally {
      if (!ready) {
        release(open);
      }
    }
  }

  private void release(OpenFile open) {
    List<OpenFile> unused;
    synchronized (this) {
      open.users--;
      unused = leastRecentlyUsed();
    }
    unused.forEach(OpenFile::close);
  }

  /** Take out of the open files the ones used longest ago, until no more than the limit are left (files in use stay). */
  private List<OpenFile> leastRecentlyUsed() {
    if (openFiles.size() <= maxOpenFiles) {
      return List.of();
    }
    List<OpenFile> unused = new java.util.ArrayList<>();
    java.util.Iterator<OpenFile> oldest = openFiles.values().iterator();
    while (openFiles.size() > maxOpenFiles && oldest.hasNext()) {
      OpenFile candidate = oldest.next();
      if (candidate.users == 0) {
        oldest.remove();
        unused.add(candidate);
      }
    }
    return unused;
  }

  /** How many files are open now (for tests). */
  synchronized int openFileCount() {
    return openFiles.size();
  }

  /**
   * Where a file is: under the name made safe for this system, or, if only a file with the name the torrent gives
   * exists (content that was shared as it is), under that name. Never outside the base directory.
   */
  private Path locate(FileEntry file) throws IOException {
    Path safe = resolve(file.path());
    checkDirectory(safe.getParent());
    if (existingFile(safe) || !file.canUseOriginalPath()) {
      return safe;
    }
    try {
      Path original = resolve(file.originalPath());
      if (Files.exists(original, LinkOption.NOFOLLOW_LINKS)) {
        checkDirectory(original.getParent());
        existingFile(original);
        return original;
      }
    } catch (java.nio.file.InvalidPathException e) {
      // a name this system cannot even express: only the safe name can be it
    }
    return safe;
  }

  private Path resolve(String name) throws IOException {
    Path path = baseDir.resolve(name).normalize();
    if (path.equals(baseDir) || !path.startsWith(baseDir)) {
      throw new IOException("Torrent payload path leaves the download directory: " + name);
    }
    return path;
  }

  private void prepareDirectory(Path directory) throws IOException {
    Path existing = directory;
    while (Files.notExists(existing, LinkOption.NOFOLLOW_LINKS) && !existing.equals(baseDir)) {
      existing = existing.getParent();
    }
    // Check the nearest existing parent before creating any directories below it.
    checkDirectory(existing);
    if (!existing.equals(directory)) {
      Files.createDirectories(directory);
      checkDirectory(directory);
    }
  }

  private void checkDirectory(Path directory) throws IOException {
    // NOFOLLOW_LINKS applies to the last component, so check the entire chain below the trusted root.
    for (Path current = directory; !current.equals(baseDir); current = current.getParent()) {
      requireDirectory(current);
    }
    requireDirectory(baseDir);
  }

  private static void requireDirectory(Path directory) throws IOException {
    BasicFileAttributes attrs = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    // Windows junctions can report isDirectory() and isOther() together.
    if (!attrs.isDirectory() || attrs.isOther()) {
      throw new IOException("Torrent payload directory is outside the download directory: " + directory);
    }
  }

  private boolean existingFile(Path path) throws IOException {
    try {
      BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (!attrs.isRegularFile()) {
        throw new IOException("Torrent payload must be a regular file: " + path);
      }
      return true;
    } catch (NoSuchFileException absent) {
      return false;
    }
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
        openFiles.values().forEach(OpenFile::close);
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
