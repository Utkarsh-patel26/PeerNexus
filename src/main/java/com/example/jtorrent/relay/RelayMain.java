package com.example.jtorrent.relay;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** The {@code peernexus relay} command: reads the settings, starts a relay and keeps it running. */
public final class RelayMain {

  private static final Map<String, String> SETTING_OF_OPTION = Map.of("--bind", "bind", "--tcp-port", "tcpPort",
      "--udp-port", "udpPort", "--http-port", "httpPort", "--ws-port", "webSocketPort", "--tls-keystore",
      "tlsKeystore");

  private RelayMain() {
  }

  /**
   * Entry point for {@code java -cp app.jar com.example.jtorrent.relay.RelayMain}, which is what the Docker image's
   * {@code peernexus relay} command runs.
   *
   * @param args the relay options
   */
  public static void main(String[] args) {
    try {
      run(List.of(args), System.getenv(), System.out, System.err);
    } catch (Exception e) {
      System.err.println("Error: " + e.getMessage());
      System.exit(1);
    }
  }

  /**
   * Start a relay from command-line arguments and the environment, and return it without waiting.
   *
   * @param args the arguments after the word relay
   * @param env the environment
   * @param out where the one-line start report goes
   * @return the running relay
   * @throws IOException if a port cannot be opened or the settings file cannot be read
   * @throws IllegalArgumentException if a setting is wrong; the message names it
   */
  public static RelayServer start(List<String> args, Map<String, String> env, PrintStream out) throws IOException {
    Path file = null;
    Map<String, String> options = new LinkedHashMap<>();
    for (int i = 0; i < args.size(); i++) {
      String name = SETTING_OF_OPTION.get(args.get(i));
      if (name == null && !args.get(i).equals("--config") && !args.get(i).equals("-c")) {
        throw new IllegalArgumentException("Unknown relay option " + args.get(i));
      }
      if (i + 1 >= args.size()) {
        throw new IllegalArgumentException(args.get(i) + " needs a value");
      }
      String value = args.get(++i);
      if (name == null) {
        file = Path.of(value);
      } else {
        options.put(name, value);
      }
    }
    RelayConfig config = RelaySettings.build(file, env, options);
    RelayServer server = new RelayServer(config);
    server.start();
    out.println("level=info msg=\"relay started\" tcp=" + server.tcpPort() + " udp=" + server.udpPort() + " http="
        + server.httpPort() + " ws=" + server.webSocketPort() + " tls=" + (config.tlsKeystore != null));
    if (server.webSocketPort() >= 0 && config.tlsKeystore == null) {
      out.println("level=warn msg=\"the WebSocket port speaks plain ws://; put a TLS-terminating reverse proxy in "
          + "front of it or give a keystore\"");
    }
    return server;
  }

  /**
   * Run a relay until the process is told to stop, then tell the nodes to go elsewhere and close.
   *
   * @param args the arguments after the word relay
   * @param env the environment
   * @param out standard output
   * @param err standard error
   * @throws Exception if the relay cannot start
   */
  public static void run(List<String> args, Map<String, String> env, PrintStream out, PrintStream err)
      throws Exception {
    RelayServer server;
    try {
      server = start(args, env, out);
    } catch (IllegalArgumentException e) {
      throw new IOException(e.getMessage(), e);
    }
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      server.shutdownGracefully();
      server.close();
      out.println("level=info msg=\"relay stopped\"");
    }, "relay-shutdown"));
    new CountDownLatch(1).await();
  }
}
