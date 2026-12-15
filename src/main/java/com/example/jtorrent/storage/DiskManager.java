package com.example.jtorrent.storage;

import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.parser.FileEntry;
import java.io.IOException;
import java.io.RandomAccessFile;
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
  private final Map<String, RandomAccessFile> openFiles;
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
    this.baseDir = baseDir;
    this.files = files;
    this.pieceLength = pieceLength;
    this.pieceCount = pieceCount;
    this.totalLength = totalLength;
    this.openFiles = new java.util.concurrent.ConcurrentHashMap<>();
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
   * Flush (fsync) a piece to disk after completion.
   *
   * @param pieceIndex the piece index
   * @throws IOException if flush fails
   */
  public void flushPiece(int pieceIndex) throws IOException {
    lock.writeLock().lock();
    try {
      long startOffset = (long) pieceIndex * pieceLength;
      int length = getPieceLength(pieceIndex);

      // Find and flush all files that contain this piece
      long currentOffset = 0;
      for (FileEntry file : files) {
        long fileEnd = currentOffset + file.length();

        // Check if piece overlaps with this file
        if (startOffset < fileEnd && (startOffset + length) > currentOffset) {
          RandomAccessFile raf = getOrOpenFile(file);
          raf.getFD().sync(); // Atomic flush
        }

        currentOffset = fileEnd;
        if (currentOffset > startOffset + length) {
          break;
        }
      }
    } finally {
      lock.writeLock().unlock();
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

        RandomAccessFile raf = getOrOpenFile(file);
        raf.seek(offsetInFile);
        raf.write(data, dataOffset, bytesToWrite);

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
    int resultOffset = 0;
    int remaining = length;
    long currentGlobalOffset = globalOffset;

    long fileStartOffset = 0;
    for (FileEntry file : files) {
      long fileEndOffset = fileStartOffset + file.length();

      // Check if current position is in this file
      if (currentGlobalOffset < fileEndOffset && remaining > 0) {
        long offsetInFile = currentGlobalOffset - fileStartOffset;
        int bytesToRead = (int) Math.min(remaining, fileEndOffset - currentGlobalOffset);

        RandomAccessFile raf = getOrOpenFile(file);
        // readers share the file under the read lock: the seek and the read must not be split by another upload
        // thread's seek (a positional channel read would do, but an interrupted reader closes a channel for all)
        int bytesRead = 0;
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

    return result;
  }

  /**
   * Get or open a RandomAccessFile for a file entry.
   *
   * @param file the file entry
   * @return the RandomAccessFile
   * @throws IOException if open fails
   */
  private synchronized RandomAccessFile getOrOpenFile(FileEntry file) throws IOException {
    if (closed) {
      throw new IOException("The disk manager is closed: " + file.path());
    }
    String pathKey = file.path();
    RandomAccessFile raf = openFiles.get(pathKey);
    if (raf == null) {
      Path filePath = locate(file);
      raf = new RandomAccessFile(filePath.toFile(), "rw");
      openFiles.put(pathKey, raf);
    }
    return raf;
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
   * Get the base directory.
   *
   * @return base directory path
   */
  public Path getBaseDir() {
    return baseDir;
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
      for (RandomAccessFile raf : openFiles.values()) {
        try {
          raf.close();
        } catch (IOException e) {
          // Ignore close errors
        }
      }
      openFiles.clear();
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
