package com.example.jtorrent.share;

/** Where a share is in its life. */
public enum ShareStatus {
  /** The content is being hashed. */
  HASHING,
  /** The content is being served. */
  SHARING,
  /** A file changed after the share was made: it is no longer served until it is shared again. */
  CONTENT_CHANGED
}
