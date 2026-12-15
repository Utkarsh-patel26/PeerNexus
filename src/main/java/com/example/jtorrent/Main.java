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
    String link = com.example.jtorrent.cli.InstanceHandoff.linkOf(java.util.List.of(args));
    if (link != null) {
      // started by the operating system to open a link: give it to the running application when there is one
      try {
        com.example.jtorrent.config.Config config = new com.example.jtorrent.config.ConfigStore(
            com.example.jtorrent.cli.LaunchOptions.configFile(java.util.List.of(args))).load();
        if (com.example.jtorrent.cli.InstanceHandoff.forward(java.nio.file.Path.of(config.getStateDirectory()), link)) {
          return;
        }
      } catch (java.io.IOException | RuntimeException e) {
        // no readable settings: fall through and open it in this process
      }
      args = new String[] {"get", link};
    }
    com.example.jtorrent.player.PlayerFactory.setFallback(
        com.example.jtorrent.player.JavaFxMediaBackend.asFallback());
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
