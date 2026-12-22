package com.example.jtorrent.cli;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.share.ShareLink;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Lets a second start of PeerNexus (the one the operating system launches when a {@code peernexus://} link, a magnet
 * link or a .torrent file is opened) hand its link to the application that is already running, instead of starting a
 * second one. The running application listens on a loopback port; the port and a random token are kept in a file in
 * the state directory that only this user can read, and a caller must present the token, so another user of the same
 * computer or a web page cannot push links into it.
 */
public final class InstanceHandoff implements AutoCloseable {

  static final String FILE = "instance.lock";
  private static final int MAX_LINE = 8 * 1024;
  private static final int TIMEOUT_MILLIS = 3000;
  private static final Logger logger = Logger.getLogger(InstanceHandoff.class);

  private final Path file;
  private final ServerSocket server;
  private final String token;
  private final Consumer<String> onLink;
  private volatile boolean closed;

  private InstanceHandoff(Path file, ServerSocket server, String token, Consumer<String> onLink) {
    this.file = file;
    this.server = server;
    this.token = token;
    this.onLink = onLink;
  }

  /**
   * Whether a text is something the operating system hands to PeerNexus: a share link, a magnet link, or a .torrent
   * file name.
   *
   * @param text an argument
   * @return true if it should be opened by the running application
   */
  public static boolean isOpenable(String text) {
    if (text == null || text.isBlank() || text.length() > MAX_LINE) {
      return false;
    }
    String lower = text.strip().toLowerCase(Locale.ROOT);
    if (lower.startsWith("magnet:?") || lower.endsWith(".torrent")) {
      return true;
    }
    if (!ShareLink.isShareLink(text.strip())) {
      return false;
    }
    try {
      ShareLink.parse(text.strip());
      return true;
    } catch (RuntimeException e) {
      return false;
    }
  }

  /**
   * The link in the arguments of a start made by the operating system: either the link alone or {@code get <link>}.
   *
   * @param args the command line
   * @return the link, or null if the arguments are anything else
   */
  public static String linkOf(List<String> args) {
    if (args.size() == 1 && isOpenable(args.get(0))) {
      return args.get(0).strip();
    }
    if (args.size() == 2 && args.get(0).equals("get") && isOpenable(args.get(1))) {
      return args.get(1).strip();
    }
    return null;
  }

  /**
   * Start listening for links from later starts.
   *
   * @param stateDirectory the folder for the lock file
   * @param onLink called, on a thread of its own, with every link received
   * @return the listener; close it when the application exits
   * @throws IOException if the port or the lock file cannot be opened
   */
  public static InstanceHandoff listen(Path stateDirectory, Consumer<String> onLink) throws IOException {
    Files.createDirectories(stateDirectory);
    ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
    byte[] random = new byte[16];
    new SecureRandom().nextBytes(random);
    String token = HexFormat.of().formatHex(random);
    Path file = stateDirectory.resolve(FILE);
    InstanceHandoff handoff = new InstanceHandoff(file, server, token, onLink);
    try {
      updateRegistration(handoff, true);
    } catch (IOException e) {
      server.close();
      throw e;
    }
    Thread thread = new Thread(handoff::acceptLoop, "instance-handoff");
    thread.setDaemon(true);
    thread.start();
    return handoff;
  }

  // A previous daemon may exit after the next daemon has published its endpoint.
  private static synchronized void updateRegistration(InstanceHandoff owner, boolean publish) throws IOException {
    Path file = owner.file;
    try (var guard = FileChannel.open(file.resolveSibling("instance.guard"), StandardOpenOption.CREATE,
        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = guard.lock()) {
      String registration = owner.server.getLocalPort() + "\n" + owner.token + "\n";
      if (!publish) {
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == registration.length()
            && Files.readString(file, StandardCharsets.UTF_8).equals(registration)) {
          Files.deleteIfExists(file);
        }
        return;
      }
      Path directory = file.toAbsolutePath().getParent();
      Path stage = directory.getFileSystem().supportedFileAttributeViews().contains("posix")
          ? Files.createTempFile(directory, ".instance-", ".tmp",
              PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
          : Files.createTempFile(directory, ".instance-", ".tmp");
      try {
        Files.writeString(stage, registration, StandardCharsets.UTF_8);
        Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(stage);
      }
    }
  }

  private void acceptLoop() {
    while (!closed) {
      try (Socket socket = server.accept()) {
        socket.setSoTimeout(TIMEOUT_MILLIS);
        serve(socket);
      } catch (IOException e) {
        if (!closed) {
          logger.debug("A hand-off connection failed: %s", e.getMessage());
        }
      }
    }
  }

  private void serve(Socket socket) throws IOException {
    String line = readLine(socket);
    boolean accepted = false;
    if (line != null) {
      int space = line.indexOf(' ');
      if (space > 0 && sameToken(line.substring(0, space)) && isOpenable(line.substring(space + 1))) {
        String link = line.substring(space + 1).strip();
        try {
          onLink.accept(link);
          accepted = true;
        } catch (RuntimeException e) {
          logger.warn("Link delivery failed. Open the PeerNexus window and retry.");
        }
      }
    }
    OutputStream out = socket.getOutputStream();
    out.write((accepted ? "ok\n" : "no\n").getBytes(StandardCharsets.US_ASCII));
    out.flush();
  }

  private boolean sameToken(String offered) {
    return MessageDigest.isEqual(offered.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
  }

  private static String readLine(Socket socket) throws IOException {
    BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    StringBuilder line = new StringBuilder();
    int c;
    while ((c = reader.read()) >= 0 && c != '\n') {
      line.append((char) c);
      if (line.length() > MAX_LINE + 64) {
        return null;
      }
    }
    return line.toString();
  }

  /**
   * Hand a link to the running application, if there is one.
   *
   * @param stateDirectory the folder of the lock file
   * @param link the link
   * @return true if a running application took it; false if none is running (or its lock file is stale)
   */
  public static boolean forward(Path stateDirectory, String link) {
    Path file = stateDirectory.resolve(FILE);
    try {
      List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      if (lines.size() < 2) {
        return false;
      }
      int port = Integer.parseInt(lines.get(0).strip());
      try (Socket socket = new Socket()) {
        socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), TIMEOUT_MILLIS);
        socket.setSoTimeout(TIMEOUT_MILLIS);
        socket.getOutputStream().write((lines.get(1).strip() + " " + link.strip() + "\n")
            .getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
        String answer = readLine(socket);
        return "ok".equals(answer);
      }
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  @Override
  public void close() {
    closed = true;
    try {
      server.close();
    } catch (IOException e) {
      // already closed
    }
    try {
      updateRegistration(this, false);
    } catch (IOException e) {
      // a stale file only makes a later forward() fail to connect, which it handles
    }
  }
}
