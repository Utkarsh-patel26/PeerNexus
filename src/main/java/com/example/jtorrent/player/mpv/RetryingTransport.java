package com.example.jtorrent.player.mpv;

import java.io.IOException;
import java.time.Duration;

/**
 * Connects to an IPC server that is still starting: mpv creates its pipe or socket a moment after the program starts,
 * and a Windows pipe has a short gap between one client and the next.
 */
final class RetryingTransport implements IpcTransport {

  private final IpcTransport inner;
  private final MpvProcess process;
  private final Duration total;

  RetryingTransport(IpcTransport inner, MpvProcess process, Duration total) {
    this.inner = inner;
    this.process = process;
    this.total = total;
  }

  @Override
  public Connection open() throws IOException {
    long deadline = System.nanoTime() + total.toNanos();
    IOException last;
    do {
      try {
        return inner.open();
      } catch (IOException e) {
        last = e;
      }
      if (!process.isAlive()) {
        String output = process.lastOutput();
        throw new IOException("mpv stopped before it could be reached" + (output.isBlank() ? "" : ": " + output.strip()),
            last);
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while connecting to mpv", e);
      }
    } while (System.nanoTime() < deadline);
    throw new IOException("mpv did not open its control channel in time", last);
  }
}
