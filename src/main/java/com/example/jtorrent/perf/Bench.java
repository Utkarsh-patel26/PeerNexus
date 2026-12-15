package com.example.jtorrent.perf;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Downloads a torrent for a fixed time and reports how it went from the inside: how fast peers were found and connected,
 * when the first piece arrived, the rate at set moments, and what the trackers, the DHT and the connect attempts did.
 * The same figures are taken from other clients from the outside by {@code scripts/bench}, so the two can be compared.
 */
public final class Bench {

  private record Sample(int second, int peers, long bytes, long rate, long pieces, double depthMean, int depthMax,
      int depthPeers, long cpuMillis, long rssKb) {
  }

  private Bench() {
  }

  /**
   * Run a benchmark download.
   *
   * @param config the settings (download folder, ports, limits)
   * @param input a .torrent file or a magnet link
   * @param seconds how long to download
   * @param out where the summary goes
   * @param err where problems go
   * @param csv a file for one row per second, or null
   * @param timelineFile a file for the events with their times, or null
   * @return the exit code
   * @throws Exception if the torrent cannot be started
   */
  public static int run(Config config, String input, int seconds, PrintStream out, PrintStream err, Path csv,
      Path timelineFile) throws Exception {
    boolean magnet = input.startsWith("magnet:");
    if (!magnet && !new File(input).isFile()) {
      err.println("Error: Torrent file not found: " + input);
      return 1;
    }
    URI uri = magnet ? URI.create(input) : new File(input).toURI();
    Timeline timeline = Timeline.shared();
    timeline.start();
    TorrentSession session = new TorrentSession(uri, Path.of(config.getDownloadDirectory()), config,
        Logger.getLogger("bench"));
    Thread worker = new Thread(() -> {
      try {
        session.start();
      } catch (Exception e) {
        err.println("Error: " + e.getMessage());
      }
    }, "bench-session");
    worker.setDaemon(true);
    worker.start();
    List<Sample> samples = new ArrayList<>();
    long lastBytes = 0;
    long begin = System.nanoTime();
    for (int second = 1; second <= seconds; second++) {
      long wake = begin + second * 1_000_000_000L;
      long wait = (wake - System.nanoTime()) / 1_000_000;
      if (wait > 0) {
        Thread.sleep(wait);
      }
      long bytes = session.getTotalDownloadedBytes();
      List<Integer> depths = session.requestDepths();
      double mean = depths.stream().mapToInt(Integer::intValue).average().orElse(0);
      int max = depths.stream().mapToInt(Integer::intValue).max().orElse(0);
      samples.add(new Sample(second, session.getConnectedPeerCount(), bytes, bytes - lastBytes,
          timeline.count("piece"), mean, max, depths.size(), cpuMillis(), rssKb()));
      lastBytes = bytes;
      if (session.isComplete()) {
        break;
      }
    }
    session.stop();
    timeline.stop();
    summarize(out, samples, timeline, seconds);
    if (csv != null) {
      writeCsv(csv, samples);
    }
    if (timelineFile != null) {
      writeTimeline(timelineFile, timeline);
    }
    return 0;
  }

  private static long cpuMillis() {
    if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
      return os.getProcessCpuTime() / 1_000_000;
    }
    return -1;
  }

  /** Resident memory in KiB where the system says so (Linux), else the heap in use. */
  private static long rssKb() {
    try {
      for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
        if (line.startsWith("VmRSS:")) {
          return Long.parseLong(line.replaceAll("[^0-9]", ""));
        }
      }
    } catch (IOException | NumberFormatException e) {
      // not Linux: fall through to the heap
    }
    Runtime runtime = Runtime.getRuntime();
    return (runtime.totalMemory() - runtime.freeMemory()) / 1024;
  }

  private static Sample at(List<Sample> samples, int second) {
    Sample found = null;
    for (Sample sample : samples) {
      if (sample.second() <= second) {
        found = sample;
      }
    }
    return found;
  }

  private static double rateAround(List<Sample> samples, int second) {
    Sample end = at(samples, second);
    Sample start = at(samples, Math.max(0, second - 10));
    if (end == null || end.second() < second - 1) {
      return -1;
    }
    long startBytes = start == null || start.second() == end.second() ? 0 : start.bytes();
    int span = start == null || start.second() == end.second() ? end.second() : end.second() - start.second();
    return (end.bytes() - startBytes) / (double) Math.max(1, span);
  }

  private static void summarize(PrintStream out, List<Sample> samples, Timeline timeline, int seconds) {
    out.println("== PeerNexus bench ==");
    out.printf(Locale.ROOT, "first peer (handshake)  : %s%n", ms(timeline.firstAt("handshake-ok")));
    out.printf(Locale.ROOT, "first piece             : %s%n", ms(timeline.firstAt("piece")));
    for (int second : new int[] {5, 10, 30, 60}) {
      Sample sample = at(samples, second);
      out.printf(Locale.ROOT, "peers at %2d s           : %s%n", second,
          sample == null || sample.second() < second ? "n/a" : Integer.toString(sample.peers()));
    }
    for (int second : new int[] {30, 60, 120}) {
      double rate = rateAround(samples, second);
      out.printf(Locale.ROOT, "rate at %3d s (10 s avg): %s%n", second, rate < 0 ? "n/a"
          : String.format(Locale.ROOT, "%.2f MB/s", rate / 1_000_000));
    }
    Sample last = samples.isEmpty() ? null : samples.get(samples.size() - 1);
    if (last != null) {
      out.printf(Locale.ROOT, "downloaded in %d s      : %.1f MB (mean %.2f MB/s)%n", last.second(),
          last.bytes() / 1e6, last.bytes() / 1e6 / last.second());
      double depthMean = samples.stream().filter(s -> s.depthPeers() > 0).mapToDouble(Sample::depthMean).average()
          .orElse(0);
      int depthMax = samples.stream().mapToInt(Sample::depthMax).max().orElse(0);
      out.printf(Locale.ROOT, "request queue per peer : mean %.1f, max %d%n", depthMean, depthMax);
      out.printf(Locale.ROOT, "cpu                     : %d ms of CPU in %d s; rss %d MB%n", last.cpuMillis(),
          last.second(), last.rssKb() / 1024);
    }
    out.printf(Locale.ROOT, "connect attempts        : %d tried, %d connected, %d timed out, %d failed%n",
        timeline.count("connect-try"), timeline.count("connect-ok"), timeline.count("connect-timeout"),
        timeline.count("connect-fail"));
    out.printf(Locale.ROOT, "unchoked by peers      : %d times by %d peers (of %d connected)%n",
        timeline.count("unchoked-us"), timeline.distinctDetails("unchoked-us"), timeline.count("handshake-ok"));
    out.printf(Locale.ROOT, "trackers                : %d asked, %d answered (first at %s), %d failed%n",
        timeline.count("tracker-ask"), timeline.count("tracker-reply"), ms(timeline.firstAt("tracker-reply")),
        timeline.count("tracker-fail"));
    out.printf(Locale.ROOT, "dht                     : %d lookups, first answer at %s%n", timeline.count("dht-ask"),
        ms(timeline.firstAt("dht-reply")));
    out.println("disk                    : " + timeline.diskSummary());
    out.println("window                  : " + seconds + " s");
  }

  private static String ms(long millis) {
    return millis < 0 ? "never" : String.format(Locale.ROOT, "%.2f s", millis / 1000.0);
  }

  private static void writeCsv(Path file, List<Sample> samples) throws IOException {
    StringBuilder text = new StringBuilder("t_s,peers,bytes,rate_bps,pieces,queue_mean,queue_max,queue_peers,cpu_ms,rss_kb\n");
    for (Sample s : samples) {
      text.append(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%.2f,%d,%d,%d,%d%n", s.second(), s.peers(), s.bytes(),
          s.rate(), s.pieces(), s.depthMean(), s.depthMax(), s.depthPeers(), s.cpuMillis(), s.rssKb()));
    }
    Files.writeString(file, text.toString());
  }

  private static void writeTimeline(Path file, Timeline timeline) throws IOException {
    StringBuilder text = new StringBuilder("ms,kind,detail,value\n");
    for (Timeline.Mark mark : timeline.marks()) {
      text.append(mark.millis()).append(',').append(mark.kind()).append(',')
          .append(mark.detail().replace(',', ';')).append(',').append(mark.value()).append('\n');
    }
    Files.writeString(file, text.toString());
  }
}
