package com.example.jtorrent.peer;

import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Arrays for the PIECE messages of a download, used again instead of allocated for every block. A block of 16 KiB arrives
 * as a frame of 16 393 bytes (type, piece, offset, block); a download of 2 GB allocates 130 000 of them, and the garbage
 * collector and the page faults of the memory it works through showed up in the profile of the native engine.
 *
 * <p>Only frames of exactly that length are pooled; any other length is allocated as before. A frame goes back with
 * {@link Message#release()} once whoever took it is done with the bytes (after the block is on disk).
 */
public final class BlockBuffers {

  /** The frame of a PIECE message with a 16 KiB block. */
  public static final int FRAME = 1 + 8 + 16384;

  private static final boolean ENABLED = !"off".equalsIgnoreCase(System.getenv("PEERNEXUS_BLOCK_POOL"));
  private static final int MAX_POOLED = 512; // 8 MiB at most
  // the frame used last goes first: it is still in the CPU's cache
  private static final ConcurrentLinkedDeque<byte[]> FREE = new ConcurrentLinkedDeque<>();
  private static final AtomicInteger FREE_COUNT = new AtomicInteger();

  private BlockBuffers() {
  }

  /**
   * An array of the length; a used one when the length is that of a block frame and one is free.
   *
   * @param length the frame length
   * @return an array of exactly that length (its contents are whatever was in it: the caller fills all of it)
   */
  static byte[] acquire(int length) {
    if (ENABLED && length == FRAME) {
      byte[] reused = FREE.poll();
      if (reused != null) {
        FREE_COUNT.decrementAndGet();
        return reused;
      }
    }
    return new byte[length];
  }

  /** Whether frames of this length are taken from the pool (and so are to be released). */
  static boolean pooled(int length) {
    return ENABLED && length == FRAME;
  }

  /**
   * Give an array back. Anything that is not a block frame, or that arrives when the pool is full, is dropped.
   *
   * @param frame the array
   */
  static void release(byte[] frame) {
    if (ENABLED && frame.length == FRAME && FREE_COUNT.get() < MAX_POOLED) {
      FREE.addFirst(frame);
      FREE_COUNT.incrementAndGet();
    }
  }

  /** How many arrays wait for reuse (for tests). */
  static int free() {
    return FREE_COUNT.get();
  }

  // ---- direct buffers: the block is read from the socket into a buffer outside the heap, and written to the file from
  // the same buffer, so no array is made and no copy is done between the two

  // Off by default: 3 to 5% less CPU in a download from eight fast peers, but its socket waits on a selector, which holds a
  // system thread for every quiet peer (200 of them: 245 threads and 3826 handles, against 48 and 843).
  private static final boolean DIRECT = ENABLED && "on".equalsIgnoreCase(System.getenv("PEERNEXUS_DIRECT_RECEIVE"));
  private static final ConcurrentLinkedDeque<ByteBuffer> FREE_DIRECT = new ConcurrentLinkedDeque<>();
  private static final AtomicInteger FREE_DIRECT_COUNT = new AtomicInteger();

  /** Whether blocks are received into direct buffers (only with the environment variable PEERNEXUS_DIRECT_RECEIVE=on). */
  public static boolean directEnabled() {
    return DIRECT;
  }

  /**
   * A direct buffer for one block frame, a used one when there is one.
   *
   * @return a cleared buffer of {@link #FRAME} bytes, or null when direct memory is not to be had (the caller reads into an
   *         array then)
   */
  static ByteBuffer acquireDirect() {
    if (!DIRECT) {
      return null;
    }
    ByteBuffer reused = FREE_DIRECT.poll();
    if (reused != null) {
      FREE_DIRECT_COUNT.decrementAndGet();
      return reused.clear();
    }
    try {
      return ByteBuffer.allocateDirect(FRAME);
    } catch (OutOfMemoryError e) {
      return null;
    }
  }

  /**
   * Give a direct buffer back; one that arrives when the pool is full is left to the collector.
   *
   * @param frame the buffer
   */
  static void releaseDirect(ByteBuffer frame) {
    if (DIRECT && frame.isDirect() && frame.capacity() == FRAME && FREE_DIRECT_COUNT.get() < MAX_POOLED) {
      FREE_DIRECT.addFirst(frame);
      FREE_DIRECT_COUNT.incrementAndGet();
    }
  }

  /** How many direct buffers wait for reuse (for tests). */
  static int freeDirect() {
    return FREE_DIRECT_COUNT.get();
  }
}
