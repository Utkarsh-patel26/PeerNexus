package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.TransferView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;

/** The rate samples the speed graph draws (one per second) with current, average and peak figures; no JavaFX. */
public final class SpeedHistory {

  private static final double KB = 1024.0;

  private final Deque<Double> download = new ArrayDeque<>();
  private final Deque<Double> upload = new ArrayDeque<>();
  private int windowSeconds;
  private double peakDownload;
  private double peakUpload;

  /**
   * Create a history.
   *
   * @param windowSeconds how many one-second samples are kept
   */
  public SpeedHistory(int windowSeconds) {
    this.windowSeconds = Math.max(1, windowSeconds);
  }

  /**
   * Add the rates of the last second.
   *
   * @param downloadBytesPerSec download rate
   * @param uploadBytesPerSec upload rate
   */
  public synchronized void add(long downloadBytesPerSec, long uploadBytesPerSec) {
    double d = downloadBytesPerSec / KB;
    double u = uploadBytesPerSec / KB;
    download.addLast(d);
    upload.addLast(u);
    peakDownload = Math.max(peakDownload, d);
    peakUpload = Math.max(peakUpload, u);
    trim();
  }

  /**
   * Change how many seconds are kept.
   *
   * @param seconds window length
   */
  public synchronized void setWindowSeconds(int seconds) {
    this.windowSeconds = Math.max(1, seconds);
    trim();
  }

  private void trim() {
    while (download.size() > windowSeconds) {
      download.removeFirst();
    }
    while (upload.size() > windowSeconds) {
      upload.removeFirst();
    }
  }

  public synchronized List<Double> downloadKBps() {
    return new ArrayList<>(download);
  }

  public synchronized List<Double> uploadKBps() {
    return new ArrayList<>(upload);
  }

  public synchronized double currentDownloadKBps() {
    return download.isEmpty() ? 0 : download.peekLast();
  }

  public synchronized double currentUploadKBps() {
    return upload.isEmpty() ? 0 : upload.peekLast();
  }

  public synchronized double averageDownloadKBps() {
    return average(download);
  }

  public synchronized double averageUploadKBps() {
    return average(upload);
  }

  private static double average(Deque<Double> samples) {
    return samples.isEmpty() ? 0 : samples.stream().mapToDouble(Double::doubleValue).sum() / samples.size();
  }

  public synchronized double peakDownloadKBps() {
    return peakDownload;
  }

  public synchronized double peakUploadKBps() {
    return peakUpload;
  }

  /** Forget the peaks (the samples stay). */
  public synchronized void resetPeaks() {
    peakDownload = 0;
    peakUpload = 0;
  }

  /** Forget everything. */
  public synchronized void clear() {
    download.clear();
    upload.clear();
    resetPeaks();
  }

  /**
   * The download rate of all the torrents together.
   *
   * @param views the torrents
   * @return bytes per second
   */
  public static long totalDownload(Collection<? extends TransferView> views) {
    return views.stream().mapToLong(TransferView::getDownloadRateBytesPerSec).sum();
  }

  /**
   * The upload rate of all the torrents together.
   *
   * @param views the torrents
   * @return bytes per second
   */
  public static long totalUpload(Collection<? extends TransferView> views) {
    return views.stream().mapToLong(TransferView::getUploadRateBytesPerSec).sum();
  }
}
