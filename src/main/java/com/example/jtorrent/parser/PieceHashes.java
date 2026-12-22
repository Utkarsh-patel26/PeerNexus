package com.example.jtorrent.parser;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Objects;
import java.util.RandomAccess;

/** Packed v1 piece hashes. Callers can inspect individual hashes without mutating the verification table. */
public final class PieceHashes extends AbstractList<byte[]> implements RandomAccess {
  private static final int WIDTH = 20;
  private final byte[] packed;

  public PieceHashes(byte[] hashes) {
    if (hashes.length % WIDTH != 0) {
      throw new IllegalArgumentException("Piece hashes length mismatch");
    }
    packed = hashes.clone();
  }

  @Override
  public int size() {
    return packed.length / WIDTH;
  }

  @Override
  public byte[] get(int index) {
    int start = Objects.checkIndex(index, size()) * WIDTH;
    return Arrays.copyOfRange(packed, start, start + WIDTH);
  }

  /** Compare directly against the packed table without allocating a temporary array. */
  public boolean matches(int index, byte[] digest) {
    int start = Objects.checkIndex(index, size()) * WIDTH;
    return Arrays.equals(digest, 0, digest.length, packed, start, start + WIDTH);
  }
}
