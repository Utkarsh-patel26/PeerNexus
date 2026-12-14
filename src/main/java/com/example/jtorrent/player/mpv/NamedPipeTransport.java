package com.example.jtorrent.player.mpv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;

/** mpv's IPC server on Windows: a named pipe such as {@code \\.\pipe\peernexus-mpv-1a2b3c}. */
public final class NamedPipeTransport implements IpcTransport {

  private final String pipe;

  /**
   * Create the transport.
   *
   * @param pipe the pipe's full name
   */
  public NamedPipeTransport(String pipe) {
    this.pipe = pipe;
  }

  @Override
  public Connection open() throws IOException {
    RandomAccessFile file = new RandomAccessFile(pipe, "rw");
    return new Connection() {
      @Override
      public InputStream in() {
        return new InputStream() {
          @Override
          public int read() throws IOException {
            return file.read();
          }

          @Override
          public int read(byte[] b, int off, int len) throws IOException {
            return file.read(b, off, len);
          }
        };
      }

      @Override
      public OutputStream out() {
        return new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            file.write(b);
          }

          @Override
          public void write(byte[] b, int off, int len) throws IOException {
            file.write(b, off, len);
          }
        };
      }

      @Override
      public void close() throws IOException {
        file.close();
      }
    };
  }
}
