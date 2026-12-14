package com.example.jtorrent.player.mpv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;

/** mpv's IPC server on macOS and Linux: a Unix domain socket. */
public final class UnixSocketTransport implements IpcTransport {

  private final Path socket;

  /**
   * Create the transport.
   *
   * @param socket the socket file mpv was told to listen on
   */
  public UnixSocketTransport(Path socket) {
    this.socket = socket;
  }

  @Override
  public Connection open() throws IOException {
    SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX);
    try {
      channel.connect(UnixDomainSocketAddress.of(socket));
    } catch (IOException e) {
      channel.close();
      throw e;
    }
    InputStream in = Channels.newInputStream(channel);
    OutputStream out = Channels.newOutputStream(channel);
    return new Connection() {
      @Override
      public InputStream in() {
        return in;
      }

      @Override
      public OutputStream out() {
        return out;
      }

      @Override
      public void close() throws IOException {
        channel.close();
      }
    };
  }
}
