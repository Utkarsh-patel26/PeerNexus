package com.example.jtorrent.scheduler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The application's one bandwidth limiter: token buckets for a global cap and an optional cap per torrent, separately
 * for upload and download. A limit of 0 means unlimited, limits can change at any time, and all timing comes from an
 * injected clock and sleeper so tests can run on a clock they control.
 *
 * <p>
 * A bucket holds at most {@link #REFILL_INTERVAL_MS} worth of bytes (but never less than {@link #MIN_BURST} bytes), so a
 * change of limit is fully in force after one refill interval and the allowance never accumulates into a large burst.
 */
public class BandwidthLimiter {

  /** Time between refills; a runtime limit change is fully effective after this long. */
  public static final long REFILL_INTERVAL_MS = 100;

  /** Smallest bucket, so very low limits still move whole packets. */
  static final long MIN_BURST = 1024;

  /** Waits without blocking a real clock in tests. */
  public interface Sleeper {
    /**
     * Wait.
     *
     * @param millis how long
     * @throws InterruptedException when interrupted
     */
    void sleep(long millis) throws InterruptedException;
  }

  private final LongSupplier clockMillis;
  private final Sleeper sleeper;
  private final Bucket globalUpload;
  private final Bucket globalDownload;
  private final Map<String, Bucket> torrentUpload = new ConcurrentHashMap<>();
  private final Map<String, Bucket> torrentDownload = new ConcurrentHashMap<>();

  /**
   * Limiter on the system clock.
   *
   * @param uploadBytesPerSec global upload cap, 0 = unlimited
   * @param downloadBytesPerSec global download cap, 0 = unlimited
   */
  public BandwidthLimiter(long uploadBytesPerSec, long downloadBytesPerSec) {
    this(uploadBytesPerSec, downloadBytesPerSec, System::currentTimeMillis, Thread::sleep);
  }

  /**
   * Limiter on an injected clock.
   *
   * @param uploadBytesPerSec global upload cap, 0 = unlimited
   * @param downloadBytesPerSec global download cap, 0 = unlimited
   * @param clockMillis millisecond clock
   * @param sleeper how to wait for tokens
   */
  public BandwidthLimiter(long uploadBytesPerSec, long downloadBytesPerSec, LongSupplier clockMillis,
      Sleeper sleeper) {
    this.clockMillis = clockMillis;
    this.sleeper = sleeper;
    this.globalUpload = new Bucket(uploadBytesPerSec);
    this.globalDownload = new Bucket(downloadBytesPerSec);
  }

  /**
   * Take what is available now, without waiting.
   *
   * @param scope torrent id (the per-torrent cap of that torrent applies too)
   * @param bytes how many bytes are wanted
   * @return how many may be sent (0 to bytes)
   */
  public long requestUpload(String scope, long bytes) {
    return request(globalUpload, torrentUpload.get(scope), bytes);
  }

  /**
   * Take what is available now, without waiting.
   *
   * @param scope torrent id (the per-torrent cap of that torrent applies too)
   * @param bytes how many bytes are wanted
   * @return how many may be received (0 to bytes)
   */
  public long requestDownload(String scope, long bytes) {
    return request(globalDownload, torrentDownload.get(scope), bytes);
  }

  /**
   * Wait until at least one byte may be sent.
   *
   * @param scope torrent id
   * @param max most bytes wanted
   * @return bytes granted (1 to max)
   * @throws InterruptedException when interrupted while waiting
   */
  public long acquireUpload(String scope, long max) throws InterruptedException {
    return acquire(globalUpload, scope, torrentUpload, max);
  }

  /**
   * Wait until at least one byte may be received.
   *
   * @param scope torrent id
   * @param max most bytes wanted
   * @return bytes granted (1 to max)
   * @throws InterruptedException when interrupted while waiting
   */
  public long acquireDownload(String scope, long max) throws InterruptedException {
    return acquire(globalDownload, scope, torrentDownload, max);
  }

  private long acquire(Bucket global, String scope, Map<String, Bucket> perTorrent, long max)
      throws InterruptedException {
    if (max <= 0) {
      return 0;
    }
    while (true) {
      long granted = request(global, perTorrent.get(scope), max);
      if (granted > 0) {
        return granted;
      }
      sleeper.sleep(10);
    }
  }

  private long request(Bucket global, Bucket torrent, long bytes) {
    if (bytes <= 0) {
      return 0;
    }
    long now = clockMillis.getAsLong();
    long allowed = bytes;
    if (torrent != null) {
      allowed = torrent.take(allowed, now);
    }
    if (allowed > 0) {
      long fromGlobal = global.take(allowed, now);
      if (torrent != null && fromGlobal < allowed) {
        torrent.giveBack(allowed - fromGlobal);
      }
      allowed = fromGlobal;
    }
    return allowed;
  }

  /**
   * Change the global upload cap; takes effect within one refill interval.
   *
   * @param bytesPerSec new cap, 0 = unlimited
   */
  public void setGlobalUploadLimit(long bytesPerSec) {
    globalUpload.setRate(bytesPerSec, clockMillis.getAsLong());
  }

  /**
   * Change the global download cap; takes effect within one refill interval.
   *
   * @param bytesPerSec new cap, 0 = unlimited
   */
  public void setGlobalDownloadLimit(long bytesPerSec) {
    globalDownload.setRate(bytesPerSec, clockMillis.getAsLong());
  }

  /**
   * Current global upload cap.
   *
   * @return bytes per second, 0 = unlimited
   */
  public long getGlobalUploadLimit() {
    return globalUpload.rate();
  }

  /**
   * Current global download cap.
   *
   * @return bytes per second, 0 = unlimited
   */
  public long getGlobalDownloadLimit() {
    return globalDownload.rate();
  }

  /**
   * Cap one torrent in addition to the global caps.
   *
   * @param scope torrent id
   * @param uploadBytesPerSec upload cap, 0 = unlimited
   * @param downloadBytesPerSec download cap, 0 = unlimited
   */
  public void setTorrentLimits(String scope, long uploadBytesPerSec, long downloadBytesPerSec) {
    long now = clockMillis.getAsLong();
    torrentUpload.computeIfAbsent(scope, k -> new Bucket(0)).setRate(uploadBytesPerSec, now);
    torrentDownload.computeIfAbsent(scope, k -> new Bucket(0)).setRate(downloadBytesPerSec, now);
  }

  /**
   * Forget a torrent's caps.
   *
   * @param scope torrent id
   */
  public void removeTorrent(String scope) {
    torrentUpload.remove(scope);
    torrentDownload.remove(scope);
  }

  /** A token bucket that refills continuously from the clock. */
  private static final class Bucket {
    private long rate;
    private double tokens;
    private long lastRefill = Long.MIN_VALUE;

    Bucket(long rate) {
      this.rate = Math.max(0, rate);
      this.tokens = capacity();
    }

    private double capacity() {
      return Math.max(MIN_BURST, rate * REFILL_INTERVAL_MS / 1000.0);
    }

    synchronized long rate() {
      return rate;
    }

    synchronized void setRate(long newRate, long now) {
      refill(now);
      rate = Math.max(0, newRate);
      tokens = Math.min(tokens, capacity());
    }

    private void refill(long now) {
      if (lastRefill == Long.MIN_VALUE) {
        lastRefill = now;
      }
      if (rate > 0 && now > lastRefill) {
        tokens = Math.min(capacity(), tokens + (now - lastRefill) * rate / 1000.0);
      }
      lastRefill = Math.max(lastRefill, now);
    }

    synchronized long take(long wanted, long now) {
      if (rate == 0) {
        return wanted;
      }
      refill(now);
      long granted = Math.min(wanted, (long) tokens);
      tokens -= granted;
      return granted;
    }

    synchronized void giveBack(long bytes) {
      if (rate > 0) {
        tokens = Math.min(capacity(), tokens + bytes);
      }
    }
  }
}
