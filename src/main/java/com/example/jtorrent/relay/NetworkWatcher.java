package com.example.jtorrent.relay;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.logging.Logger;
import java.util.Set;
import java.util.function.Supplier;

/** Notices when this computer's own addresses change (Wi-Fi to cable, VPN up or down, a new lease). */
public final class NetworkWatcher implements AutoCloseable {

  private static final Logger logger = Logger.getLogger(NetworkWatcher.class);

  private final Supplier<Set<String>> addresses;
  private final PeriodicRunner runner;
  private final long periodMillis;
  private final Runnable onChange;
  private Set<String> last = Set.of();
  private Runnable cancel;

  /**
   * Create a watcher.
   *
   * @param addresses lists this computer's current non-loopback addresses
   * @param runner runs the check periodically
   * @param periodMillis how often to check
   * @param onChange called once for every change that is seen
   */
  public NetworkWatcher(Supplier<Set<String>> addresses, PeriodicRunner runner, long periodMillis,
      Runnable onChange) {
    this.addresses = addresses;
    this.runner = runner;
    this.periodMillis = periodMillis;
    this.onChange = onChange;
  }

  /** Take the starting list and begin checking. */
  public synchronized void start() {
    last = read().orElse(Set.of());
    cancel = runner.schedule(periodMillis, this::check);
  }

  private java.util.Optional<Set<String>> read() {
    try {
      return java.util.Optional.of(Set.copyOf(addresses.get()));
    } catch (RuntimeException e) {
      logger.warn("The list of this computer's addresses could not be read: {}", e.getMessage());
      return java.util.Optional.empty();
    }
  }

  private void check() {
    boolean changed;
    synchronized (this) {
      java.util.Optional<Set<String>> now = read();
      changed = now.isPresent() && !now.get().equals(last);
      now.ifPresent(set -> last = set);
    }
    if (changed) {
      onChange.run();
    }
  }

  /**
   * This computer's addresses as the system reports them.
   *
   * @return the host addresses of the interfaces that are up, loopback and link-local ones left out
   */
  public static Set<String> systemAddresses() {
    Set<String> found = new java.util.HashSet<>();
    try {
      java.util.Enumeration<java.net.NetworkInterface> interfaces = java.net.NetworkInterface.getNetworkInterfaces();
      while (interfaces != null && interfaces.hasMoreElements()) {
        java.net.NetworkInterface network = interfaces.nextElement();
        if (!network.isUp() || network.isLoopback()) {
          continue;
        }
        for (java.net.InetAddress address : java.util.Collections.list(network.getInetAddresses())) {
          if (!address.isLoopbackAddress() && !address.isLinkLocalAddress()) {
            String text = address.getHostAddress();
            int zone = text.indexOf('%');
            found.add(zone > 0 ? text.substring(0, zone) : text);
          }
        }
      }
    } catch (java.net.SocketException e) {
      logger.warn("The network interfaces could not be listed: {}", e.getMessage());
    }
    return found;
  }

  @Override
  public synchronized void close() {
    if (cancel != null) {
      cancel.run();
      cancel = null;
    }
  }
}
