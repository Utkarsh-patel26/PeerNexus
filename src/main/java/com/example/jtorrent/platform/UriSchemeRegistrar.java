package com.example.jtorrent.platform;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Makes {@code peernexus://} links open PeerNexus on Windows, for the current user only (the keys are under
 * {@code HKEY_CURRENT_USER}, so no administrator rights are needed). It runs each time the application starts, so a
 * moved or updated installation fixes the entry by itself. Other systems register the scheme in their installer.
 */
public final class UriSchemeRegistrar {

  /** What came of a registration. */
  public enum Result {
    /** The keys were written. */
    REGISTERED,
    /** This system does not register schemes this way. */
    UNSUPPORTED,
    /** The program was not started from an installed launcher, so there is nothing to point the scheme at. */
    NO_LAUNCHER
  }

  /** One registry value: a key under {@code HKEY_CURRENT_USER}, a value name (null for the key's default) and text. */
  public record Entry(String key, String name, String value) {
  }

  /** Writes registry values; replaced in tests. */
  public interface Registry {
    /**
     * Write one value, creating the key when needed.
     *
     * @param entry the value
     * @throws IOException if it could not be written
     */
    void write(Entry entry) throws IOException;
  }

  private UriSchemeRegistrar() {
  }

  /**
   * The values that make a scheme open an application.
   *
   * @param scheme the scheme without the colon, for example {@code peernexus}
   * @param launcher the full path of the program to start
   * @return the values, in the order they are written
   */
  public static List<Entry> entries(String scheme, String launcher) {
    String base = "Software\\Classes\\" + scheme;
    List<Entry> entries = new ArrayList<>();
    entries.add(new Entry(base, null, "URL:PeerNexus share link"));
    entries.add(new Entry(base, "URL Protocol", ""));
    entries.add(new Entry(base + "\\DefaultIcon", null, "\"" + launcher + "\",0"));
    entries.add(new Entry(base + "\\shell\\open\\command", null, "\"" + launcher + "\" get \"%1\""));
    return entries;
  }

  /**
   * Register a scheme for the current user.
   *
   * @param scheme the scheme without the colon
   * @param launcher the full path of the program to start, or null when none is known
   * @param registry where to write
   * @param windows whether this is Windows
   * @return what was done
   * @throws IOException if a value could not be written
   */
  public static Result register(String scheme, String launcher, Registry registry, boolean windows)
      throws IOException {
    if (!windows) {
      return Result.UNSUPPORTED;
    }
    if (launcher == null || launcher.isBlank()) {
      return Result.NO_LAUNCHER;
    }
    if (!scheme.matches("[a-z][a-z0-9+.-]*")) {
      throw new IllegalArgumentException("Not a URL scheme: " + scheme);
    }
    for (Entry entry : entries(scheme, launcher)) {
      registry.write(entry);
    }
    return Result.REGISTERED;
  }

  /**
   * Register {@code peernexus://} for the program that is running, when it was started from the installed launcher.
   *
   * @return what was done
   * @throws IOException if the registry could not be written
   */
  public static Result registerThisInstallation() throws IOException {
    boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    return register("peernexus", System.getProperty("jpackage.app-path"), regExe(), windows);
  }

  /**
   * A registry that is written with {@code reg.exe} (part of Windows).
   *
   * @return the writer
   */
  public static Registry regExe() {
    return entry -> {
      List<String> command = new ArrayList<>(List.of("reg", "add", "HKCU\\" + entry.key()));
      if (entry.name() == null) {
        command.add("/ve");
      } else {
        command.addAll(List.of("/v", entry.name()));
      }
      // Java passes a quote inside an argument as it is, and reg.exe then reads the value as several arguments
      command.addAll(List.of("/t", "REG_SZ", "/d", entry.value().replace("\"", "\\\""), "/f"));
      Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      try {
        if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
          process.destroyForcibly();
          throw new IOException("reg.exe did not finish");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while writing the registry", e);
      }
      if (process.exitValue() != 0) {
        throw new IOException("reg.exe failed: " + output.strip());
      }
    };
  }
}
