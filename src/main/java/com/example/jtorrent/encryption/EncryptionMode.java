package com.example.jtorrent.encryption;

import java.util.Locale;

/** What the client does about Message Stream Encryption. */
public enum EncryptionMode {
  /** Never encrypt; encrypted connections are refused. */
  DISABLED,
  /** Prefer encrypted connections, fall back to plaintext when the other side does not understand them. */
  ENABLED,
  /** Only encrypted connections; plaintext peers are refused. */
  FORCED;

  /**
   * The mode as written in the settings file.
   *
   * @return lower-case name
   */
  public String id() {
    return name().toLowerCase(Locale.ROOT);
  }

  /**
   * Parse a settings value.
   *
   * @param text disabled, enabled or forced (any case)
   * @return the mode
   * @throws IllegalArgumentException for anything else
   */
  public static EncryptionMode parse(String text) {
    if (text != null) {
      for (EncryptionMode mode : values()) {
        if (mode.id().equalsIgnoreCase(text.trim())) {
          return mode;
        }
      }
    }
    throw new IllegalArgumentException("Encryption must be one of disabled, enabled, forced");
  }
}
