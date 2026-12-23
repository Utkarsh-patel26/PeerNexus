package com.example.jtorrent.support;

import com.example.jtorrent.player.mpv.IpcTransport;
import com.example.jtorrent.player.mpv.MpvProcess;
import com.example.jtorrent.util.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A scripted stand-in for mpv's JSON IPC server on loopback: it answers the commands the player sends the way mpv does,
 * pushes the events and property changes mpv would, and can be told to fail, to stay silent or to stop.
 */
public final class FakeMpv implements AutoCloseable {

  private record Observer(Connection connection, long id, String name) {
  }

  private final ServerSocket server;
  private final List<Connection> connections = new CopyOnWriteArrayList<>();
  private final List<Observer> observers = new CopyOnWriteArrayList<>();
  private final List<List<Object>> received = new CopyOnWriteArrayList<>();
  private final Map<String, Object> properties = new java.util.concurrent.ConcurrentHashMap<>();
  private final List<Map<String, Object>> tracks = new CopyOnWriteArrayList<>();
  private final AtomicBoolean alive = new AtomicBoolean(true);
  private volatile String failLoadMarker;
  private volatile String failLoadReason = "loading failed";
  private volatile boolean silent;
  private final Map<String, String> failing = new java.util.concurrent.ConcurrentHashMap<>();
  private volatile CountDownLatch holdRestart;
  private volatile CountDownLatch holdSeekEvent;
  private volatile boolean holdLoads;
  private volatile double duration = 120.0;

  /**
   * Start listening on a free loopback port.
   *
   * @throws IOException if no port can be had
   */
  public FakeMpv() throws IOException {
    server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
    properties.put("pause", true);
    properties.put("volume", 100L);
    properties.put("speed", 1.0);
    properties.put("paused-for-cache", false);
    properties.put("cache-buffering-state", 100L);
    properties.put("eof-reached", false);
    Thread acceptor = new Thread(() -> {
      while (alive.get()) {
        try {
          Socket socket = server.accept();
          Connection connection = new Connection(socket);
          connections.add(connection);
          Thread reader = new Thread(connection::run, "fake-mpv-connection");
          reader.setDaemon(true);
          reader.start();
        } catch (IOException e) {
          return;
        }
      }
    }, "fake-mpv-accept");
    acceptor.setDaemon(true);
    acceptor.start();
  }

  /**
   * How a client connects to this server.
   *
   * @return the transport
   */
  public IpcTransport transport() {
    return () -> {
      Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
      return new IpcTransport.Connection() {
        @Override
        public InputStream in() {
          try {
            return socket.getInputStream();
          } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
          }
        }

        @Override
        public OutputStream out() {
          try {
            return socket.getOutputStream();
          } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
          }
        }

        @Override
        public void close() throws IOException {
          socket.close();
        }
      };
    };
  }

  /**
   * The process as the backend sees it: alive until it is killed or {@link #stop()} is called.
   *
   * @return the process
   */
  public MpvProcess process() {
    return new MpvProcess() {
      @Override
      public boolean isAlive() {
        return alive.get();
      }

      @Override
      public void kill() {
        stop();
      }

      @Override
      public String lastOutput() {
        return "fake mpv output";
      }
    };
  }

  /** Stop as if the mpv process ended: every connection is closed. */
  public void stop() {
    if (alive.getAndSet(false)) {
      try {
        server.close();
      } catch (IOException e) {
        // closing anyway
      }
      connections.forEach(Connection::close);
    }
  }

  /**
   * Whether the process was ended (by {@link #stop()} or by the backend killing it).
   *
   * @return true when it is no longer running
   */
  public boolean stopped() {
    return !alive.get();
  }

  /**
   * The commands received so far, each as its list of arguments.
   *
   * @return a copy
   */
  public List<List<Object>> commands() {
    return new ArrayList<>(received);
  }

  /**
   * How many times a command was received.
   *
   * @param name the command's name, for example {@code "seek"}
   * @return the number of times
   */
  public long count(String name) {
    return received.stream().filter(command -> command.get(0).equals(name)).count();
  }

  /**
   * Make a {@code loadfile} of a URL that contains this text fail the way mpv fails.
   *
   * @param marker the text in the URL
   * @param reason the {@code file_error} mpv reports
   */
  public void failLoadsOf(String marker, String reason) {
    this.failLoadMarker = marker;
    this.failLoadReason = reason;
  }

  /**
   * Answer a command with an error, as mpv does when it cannot do what is asked.
   *
   * @param command the command's name
   * @param error the error text mpv gives
   */
  public void failCommand(String command, String error) {
    failing.put(command, error);
  }

  /**
   * Stop answering commands (mpv hung).
   *
   * @param silent true to stop answering
   */
  public void setSilent(boolean silent) {
    this.silent = silent;
  }

  /**
   * Hold back the {@code playback-restart} event after a seek until {@link #releaseRestart()}.
   */
  public void holdRestart() {
    this.holdRestart = new CountDownLatch(1);
  }

  /** Accept files, but never say that one is open. */
  public void holdLoads() {
    this.holdLoads = true;
  }

  /** Hold back the {@code seek} event of the next seek until {@link #releaseSeekEvent()}. */
  public void holdSeekEvent() {
    this.holdSeekEvent = new CountDownLatch(1);
  }

  /** Let a held {@code seek} event through. */
  public void releaseSeekEvent() {
    CountDownLatch latch = holdSeekEvent;
    if (latch != null) {
      latch.countDown();
    }
  }

  /** Let a held {@code playback-restart} through. */
  public void releaseRestart() {
    CountDownLatch latch = holdRestart;
    if (latch != null) {
      latch.countDown();
    }
  }

  /**
   * Set the length of the next file.
   *
   * @param seconds the duration mpv reports
   */
  public void setDuration(double seconds) {
    this.duration = seconds;
  }

  /**
   * Set the tracks the next file has.
   *
   * @param audio the number of audio tracks
   * @param subtitles the number of subtitle tracks
   */
  public void setTracks(int audio, int subtitles) {
    tracks.clear();
    tracks.add(track(1, "video", "", "", "h264", true, false));
    for (int i = 1; i <= audio; i++) {
      tracks.add(track(i, "audio", i == 1 ? "Main" : "Commentary", i == 1 ? "eng" : "fra", "eac3", i == 1, false));
    }
    for (int i = 1; i <= subtitles; i++) {
      tracks.add(track(i, "sub", "", i == 1 ? "eng" : "deu", "subrip", false, false));
    }
  }

  private static Map<String, Object> track(int id, String type, String title, String lang, String codec,
      boolean selected, boolean external) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("id", (long) id);
    map.put("type", type);
    map.put("title", title);
    map.put("lang", lang);
    map.put("codec", codec);
    map.put("selected", selected);
    map.put("external", external);
    return map;
  }

  /**
   * Change a property as if mpv did, and tell the observers.
   *
   * @param name the property
   * @param value the new value
   */
  public void push(String name, Object value) {
    properties.put(name, value);
    notifyObservers(name);
  }

  /**
   * Send an event to every connection.
   *
   * @param event the event's fields
   */
  public void broadcast(Map<String, Object> event) {
    connections.forEach(connection -> connection.send(event));
  }

  /** One at a time, as mpv does: a value read before a change must not be sent after it. */
  private synchronized void notifyObservers(String name) {
    for (Observer observer : observers) {
      if (observer.name().equals(name)) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("event", "property-change");
        event.put("id", observer.id());
        event.put("name", name);
        event.put("data", properties.get(name));
        observer.connection().send(event);
      }
    }
  }

  @Override
  public void close() {
    stop();
  }

  private final class Connection {
    private final Socket socket;

    Connection(Socket socket) {
      this.socket = socket;
    }

    synchronized void send(Map<String, Object> message) {
      try {
        socket.getOutputStream().write((Json.write(message) + "\n").getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
      } catch (IOException e) {
        // the client went away
      }
    }

    void close() {
      try {
        socket.close();
      } catch (IOException e) {
        // closed already
      }
    }

    void run() {
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          Map<?, ?> request = (Map<?, ?>) Json.parse(line);
          @SuppressWarnings("unchecked")
          List<Object> command = (List<Object>) request.get("command");
          received.add(command);
          if (silent) {
            continue;
          }
          Object id = request.get("request_id");
          String refusal = failing.get(String.valueOf(command.get(0)));
          if (refusal != null) {
            reply(id, refusal, null);
            continue;
          }
          Map<String, Object> reply = new LinkedHashMap<>();
          Object data = null;
          String error = "success";
          switch (String.valueOf(command.get(0))) {
            case "observe_property" -> {
              long observerId = ((Number) command.get(1)).longValue();
              String name = String.valueOf(command.get(2));
              observers.add(new Observer(this, observerId, name));
              if (properties.containsKey(name)) {
                notifyObservers(name);
              }
            }
            case "get_property" -> {
              Object value = properties.get(String.valueOf(command.get(1)));
              if (value == null) {
                error = "property unavailable";
              }
              data = value;
            }
            case "set_property" -> {
              Object value = command.get(2);
              String name = String.valueOf(command.get(1));
              if (name.equals("aid") || name.equals("sid")) {
                select(name, value);
              }
              properties.put(name, value);
              notifyObservers(name);
            }
            case "loadfile" -> {
              reply(id, "success", null);
              if (!holdLoads) {
                load(String.valueOf(command.get(1)));
              }
              continue;
            }
            case "seek" -> {
              reply(id, "success", null);
              seek(Double.parseDouble(String.valueOf(command.get(1))));
              continue;
            }
            case "sub-add" -> {
              long next = tracks.stream().filter(t -> "sub".equals(t.get("type"))).count() + 1;
              tracks.add(track((int) next, "sub", String.valueOf(command.get(3)), "", "subrip", true, true));
              properties.put("track-list", new ArrayList<>(tracks));
              notifyObservers("track-list");
            }
            case "quit" -> {
              reply(id, "success", null);
              stop();
              return;
            }
            default -> error = "invalid parameter";
          }
          reply(id, error, data);
        }
      } catch (IOException e) {
        // the connection ended
      }
    }

    private void reply(Object id, String error, Object data) {
      Map<String, Object> reply = new LinkedHashMap<>();
      reply.put("error", error);
      if (data != null) {
        reply.put("data", data);
      }
      reply.put("request_id", id);
      send(reply);
    }

    private void select(String property, Object value) {
      String type = property.equals("aid") ? "audio" : "sub";
      for (Map<String, Object> track : tracks) {
        if (type.equals(track.get("type"))) {
          track.put("selected", value instanceof Number number && number.longValue() == ((Number) track.get("id")).longValue());
        }
      }
      properties.put("track-list", new ArrayList<>(tracks));
      notifyObservers("track-list");
    }

    private void load(String url) {
      String marker = failLoadMarker;
      if (marker != null && url.contains(marker)) {
        Map<String, Object> end = new LinkedHashMap<>();
        end.put("event", "end-file");
        end.put("reason", "error");
        end.put("file_error", failLoadReason);
        broadcast(end);
        return;
      }
      broadcast(new LinkedHashMap<>(Map.of("event", "start-file")));
      properties.put("duration", duration);
      properties.put("time-pos", 0.0);
      properties.put("eof-reached", false);
      properties.put("track-list", new ArrayList<>(tracks));
      broadcast(new LinkedHashMap<>(Map.of("event", "file-loaded")));
      notifyObservers("duration");
      notifyObservers("track-list");
      notifyObservers("time-pos");
    }

    private void seek(double seconds) {
      properties.put("time-pos", seconds);
      CountDownLatch hold = holdRestart;
      CountDownLatch holdSeek = holdSeekEvent;
      Thread thread = new Thread(() -> {
        try {
          if (holdSeek != null) {
            holdSeek.await();
          }
          broadcast(new LinkedHashMap<>(Map.of("event", "seek")));
          if (hold != null) {
            hold.await();
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
        notifyObservers("time-pos");
        broadcast(new LinkedHashMap<>(Map.of("event", "playback-restart")));
      }, "fake-mpv-seek");
      thread.setDaemon(true);
      thread.start();
    }
  }
}
