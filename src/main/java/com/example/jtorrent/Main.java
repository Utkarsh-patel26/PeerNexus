package com.example.jtorrent;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.web.HeadlessServer;

/**
 * The one entry point. With no arguments (or {@code serve}) it runs the server: the REST API, the WebSocket stream, the
 * media stream server and the browser interface; the other commands are described by {@code --help}.
 */
public final class Main {

  private Main() {
    throw new AssertionError("Main class should not be instantiated");
  }

  /**
   * Main entry point.
   *
   * @param args command-line arguments
   */
  public static void main(String[] args) {
    int code = run(args);
    if (code != 0) {
      System.exit(code);
    }
  }

  /**
   * What {@link #main} does, returning the exit code instead of ending the process, so a test can run the real entry
   * point and read the code.
   *
   * @param args command-line arguments
   * @return the exit code (0 when it went well)
   */
  public static int run(String[] args) {
    // started with nothing to say (a double click): serve this computer only, and show the page
    final boolean bare = args.length == 0;
    Cli cli = new Cli(System.out, System.err, launchArgs -> {
      com.example.jtorrent.logging.DiagnosticDump.installCrashHandler(java.nio.file.Path.of("diagnostics"));
      HeadlessServer.main((bare ? java.util.List.of("--bind", "127.0.0.1", "--open") : launchArgs).toArray(new String[0]));
    });
    return cli.run(args);
  }
}
