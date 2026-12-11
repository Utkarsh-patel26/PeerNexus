package com.example.jtorrent;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.gui.JTorrentApplication;
import com.example.jtorrent.web.HeadlessServer;
import javafx.application.Application;

/**
 * Entry point. With no arguments (or {@code --gui}) it opens the desktop application; {@code serve} runs the headless
 * server; the other commands are described by {@code --help}.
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
    Cli cli = new Cli(System.out, System.err,
        launchArgs -> {
          com.example.jtorrent.logging.DiagnosticDump.installCrashHandler(java.nio.file.Path.of("diagnostics"));
          JTorrentApplication.setLaunchArguments(launchArgs);
          Application.launch(JTorrentApplication.class, launchArgs.toArray(new String[0]));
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
