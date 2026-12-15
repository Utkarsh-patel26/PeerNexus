package com.example.jtorrent;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.web.HeadlessServer;

/**
 * Entry point of the headless daemon, the program that is built as a native executable. It has the commands of
 * {@link Main} but nothing of the desktop application, so nothing of JavaFX is reachable from here.
 */
public final class DaemonMain {

  private DaemonMain() {
    throw new AssertionError("DaemonMain class should not be instantiated");
  }

  /**
   * Main entry point.
   *
   * @param args command-line arguments
   */
  public static void main(String[] args) {
    Cli cli = new Cli(System.out, System.err,
        launchArgs -> {
          throw new IllegalStateException("This build has no desktop application: use 'serve' (see --help)");
        },
        launchArgs -> {
          com.example.jtorrent.logging.DiagnosticDump.installCrashHandler(java.nio.file.Path.of("diagnostics"));
          HeadlessServer.main(launchArgs.toArray(new String[0]));
        });
    int code = cli.run(args);
    if (code != 0) {
      System.exit(code);
    }
  }
}
