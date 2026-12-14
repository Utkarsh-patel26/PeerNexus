package com.example.jtorrent.player.mpv;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * A way to connect to mpv's JSON IPC server. Each {@link #open()} makes a new connection: the backend uses one to send
 * commands (write, then read the reply, one at a time) and one to receive events (written only at the start), because
 * a Windows named pipe handle cannot read and write at the same moment.
 */
public interface IpcTransport {

  /** One connection to the IPC server. */
  interface Connection extends Closeable {
    /**
     * What mpv sends.
     *
     * @return the stream
     */
    InputStream in();

    /**
     * What is sent to mpv.
     *
     * @return the stream
     */
    OutputStream out();
  }

  /**
   * Connect.
   *
   * @return the connection
   * @throws IOException if the server is not there (yet)
   */
  Connection open() throws IOException;
}
