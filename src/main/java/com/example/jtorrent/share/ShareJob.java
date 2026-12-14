package com.example.jtorrent.share;

import java.util.concurrent.CompletableFuture;

/** A share being made in the background. */
public final class ShareJob {

  private final CompletableFuture<Share> result = new CompletableFuture<>();
  private volatile boolean cancelled;
  private volatile Progress progress = new Progress(0, 0, -1);

  /** Completes with the share, or exceptionally (CancellationException when cancelled). */
  public CompletableFuture<Share> result() {
    return result;
  }

  /** Stop hashing and remove everything made so far. */
  public void cancel() {
    cancelled = true;
  }

  public boolean isCancelled() {
    return cancelled;
  }

  public Progress progress() {
    return progress;
  }

  void progress(Progress progress) {
    this.progress = progress;
  }
}
