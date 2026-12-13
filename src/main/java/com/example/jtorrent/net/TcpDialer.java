package com.example.jtorrent.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardSocketOptions;

/** Opens an outgoing TCP connection from a chosen local port (the port a hole punch leaves from). */
@FunctionalInterface
public interface TcpDialer {

  /**
   * Connect.
   *
   * @param localPort the port to leave from (the listening port, so a NAT maps it the same way for everyone)
   * @param remote where to
   * @param timeoutMillis how long this attempt may take
   * @return the connected socket
   * @throws IOException if the attempt failed
   */
  Socket dial(int localPort, InetSocketAddress remote, int timeoutMillis) throws IOException;

  /**
   * The system's sockets, with address and port reuse so the listener may keep the port.
   *
   * @return the dialer
   */
  static TcpDialer system() {
    return (localPort, remote, timeoutMillis) -> {
      Socket socket = new Socket();
      try {
        socket.setReuseAddress(true);
        try {
          socket.setOption(StandardSocketOptions.SO_REUSEPORT, true);
        } catch (UnsupportedOperationException | IOException e) {
          // not everywhere: SO_REUSEADDR is enough where the listener shares the port
        }
        socket.bind(new InetSocketAddress(localPort));
        socket.connect(remote, timeoutMillis);
        return socket;
      } catch (IOException e) {
        try {
          socket.close();
        } catch (IOException ignored) {
          // nothing to close
        }
        throw e;
      }
    };
  }
}
