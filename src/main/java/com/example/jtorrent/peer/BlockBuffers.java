package com.example.jtorrent.peer;

import java.util.concurrent.ConcurrentLinkedQueue;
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
  private static final ConcurrentLinkedQueue<byte[]> FREE = new ConcurrentLinkedQueue<>();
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
      FREE.add(frame);
      FREE_COUNT.incrementAndGet();
    }
  }

  /** How many arrays wait for reuse (for tests). */
  static int free() {
    return FREE_COUNT.get();
  }
}
