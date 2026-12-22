package com.example.jtorrent.web;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.room.Room;
import com.example.jtorrent.room.RoomException;
import com.example.jtorrent.room.RoomService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Watch-party rooms over REST: make one, join one by its link, chat, react and leave. What happens comes over the WebSocket. */
public class RoomController {

  private final AppServices services;

  /**
   * Create the controller.
   *
   * @param services the shared services
   */
  public RoomController(AppServices services) {
    this.services = services;
  }

  /**
   * The rooms this node is in.
   *
   * @return JSON envelope with a list of rooms
   */
  public String list() {
    RoomService rooms = services.rooms();
    List<Object> all = new ArrayList<>();
    for (Room room : rooms.rooms()) {
      all.add(rooms.snapshot(room));
    }
    return JsonResponse.success(all);
  }

  /**
   * One room with its members and its last messages.
   *
   * @param id the room's id
   * @return JSON envelope
   */
  public String get(String id) {
    RoomService rooms = services.rooms();
    return JsonResponse.success(rooms.snapshot(find(rooms, id)));
  }

  /**
   * Make a room.
   *
   * @param body {@code {"name": "Friday night", "displayName": "Ada"}}, both optional; with {@code "autoHost": true} also
   *     {@code "mode": "internet" | "local"} and {@code "relay"}
   * @return JSON envelope with the room and its invitation links
   */
  public String create(String body) {
    Map<String, Object> request = body == null || body.isBlank() ? Map.of() : JsonResponse.parse(body);
    RoomService rooms = services.rooms();
    if (Boolean.TRUE.equals(request.get("autoHost"))) {
      return guarded(() -> JsonResponse.success(rooms.snapshot(rooms.createParty(text(request, "name"),
          text(request, "displayName"), text(request, "relay"), text(request, "mode")))));
    }
    return guarded(() -> JsonResponse.success(rooms.snapshot(rooms.create(text(request, "name"),
        text(request, "displayName")))));
  }

  /**
   * The ways this node could host a party now.
   *
   * @return JSON envelope, see {@link RoomService#hosting}
   */
  public String hosting() {
    return JsonResponse.success(services.rooms().hosting());
  }

  /**
   * Make a short code for the room's invitation (host only).
   *
   * @param id the room's id
   * @return JSON envelope with the room
   */
  public String makeCode(String id) {
    RoomService rooms = services.rooms();
    return guarded(() -> {
      Room room = find(rooms, id);
      rooms.makeCode(id);
      return JsonResponse.success(rooms.snapshot(room));
    });
  }

  /**
   * End the room's code before its time.
   *
   * @param id the room's id
   * @return JSON envelope
   */
  public String endCode(String id) {
    RoomService rooms = services.rooms();
    return guarded(() -> {
      find(rooms, id);
      rooms.endCode(id);
      return JsonResponse.success(Map.of("ended", true));
    });
  }

  /**
   * The videos in the downloads and shared folders, for the host to choose from. Only this computer's own page gets this
   * list; the room sees no more than the name of what is shared.
   *
   * @param id the room's id
   * @return JSON envelope with {@code videos} (path, name, folder, size, finished) and {@code more}
   */
  public String videos(String id) {
    RoomService rooms = services.rooms();
    return guarded(() -> {
      hostOf(rooms, id);
      return JsonResponse.success(services.shareableVideos());
    });
  }

  /**
   * Try again to open what the room watches, after it failed here.
   *
   * @param id the room's id
   * @return JSON envelope
   */
  public String retryWatch(String id) {
    return guarded(() -> {
      services.watchParties().party(id).retryOpen();
      return JsonResponse.success(Map.of("retrying", true));
    });
  }

  /**
   * Join a room.
   *
   * @param body {@code {"link": "peernexus://room/...", "displayName": "Ada"}}
   * @return JSON envelope with the room
   */
  public String join(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    String link = text(request, "link");
    if (link == null) {
      throw new HttpStatusException(400, "\"link\" is required");
    }
    RoomService rooms = services.rooms();
    if (Boolean.TRUE.equals(request.get("useInviteRelay"))) {
      return guarded(() -> JsonResponse.success(rooms.snapshot(rooms.joinParty(link, text(request, "displayName")))));
    }
    return guarded(() -> JsonResponse.success(rooms.snapshot(rooms.join(link, text(request, "displayName")))));
  }

  /**
   * Say something in a room.
   *
   * @param id the room's id
   * @param body {@code {"text": "hello"}}
   * @return JSON envelope
   */
  public String say(String id, String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    String text = text(request, "text");
    String messageId = text(request, "messageId");
    if (request.containsKey("messageId") && messageId == null) {
      throw new HttpStatusException(400, "A message ID cannot be empty");
    }
    if (text == null) {
      throw new HttpStatusException(400, "\"text\" is required");
    }
    RoomService rooms = services.rooms();
    return guarded(() -> {
      find(rooms, id).say(text, messageId);
      return JsonResponse.success(Map.of("sent", true));
    });
  }

  /**
   * The ICE servers for a call in a room (TURN credentials from the room's relay, or none).
   *
   * @param id the room's id
   * @return JSON envelope with {@code iceServers}
   */
  public String ice(String id) {
    RoomService rooms = services.rooms();
    return guarded(() -> {
      find(rooms, id);
      return JsonResponse.success(Map.of("iceServers", rooms.iceServers(id)));
    });
  }

  /**
   * How to join the room's LiveKit server for a call with many people.
   *
   * @param id the room's id
   * @return JSON envelope with {@code sfu}: {@code url} and {@code token}, or an empty object when there is none
   */
  public String sfu(String id) {
    RoomService rooms = services.rooms();
    return guarded(() -> {
      find(rooms, id);
      return JsonResponse.success(Map.of("sfu", rooms.sfu(id)));
    });
  }

  /**
   * What the host does about the people in the room.
   *
   * @param id the room's id
   * @param body {@code {"action": "mute" | "remove" | "allow-control" | "revoke-control" | "offer-host", "nodeId": "..."}} or
   *     {@code {"action": "lock" | "unlock" | "cancel-offer" | "accept-host" | "decline-host"}}; allow-control lets that person play, pause, seek and change the speed
   * @return JSON envelope
   */
  public String moderate(String id, String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    String action = text(request, "action");
    String nodeId = text(request, "nodeId");
    if (action == null) {
      throw new HttpStatusException(400, "\"action\" is required: mute, remove, allow-control, revoke-control, lock or unlock");
    }
    RoomService rooms = services.rooms();
    return guarded(() -> {
      switch (action) {
        case "mute", "remove" -> {
          if (nodeId == null) {
            throw new HttpStatusException(400, "\"nodeId\" is required");
          }
          if (action.equals("mute")) {
            rooms.askToMute(id, nodeId);
          } else {
            rooms.remove(id, nodeId);
          }
        }
        case "allow-control", "revoke-control" -> {
          if (nodeId == null) {
            throw new HttpStatusException(400, "\"nodeId\" is required");
          }
          services.watchParties().party(id)
              .allowControl(com.example.jtorrent.util.Base32.decode(nodeId), action.equals("allow-control"));
        }
        case "offer-host" -> {
          if (nodeId == null) {
            throw new HttpStatusException(400, "\"nodeId\" is required");
          }
          rooms.offerHost(id, nodeId);
        }
        case "cancel-offer" -> rooms.offerHost(id, null);
        case "accept-host" -> rooms.answerOffer(id, true);
        case "decline-host" -> rooms.answerOffer(id, false);
        case "lock" -> rooms.setLocked(id, true);
        case "unlock" -> rooms.setLocked(id, false);
        default -> throw new HttpStatusException(400,
            "\"action\" must be mute, remove, allow-control, revoke-control, offer-host, cancel-offer, accept-host, "
                + "decline-host, lock or unlock");
      }
      return JsonResponse.success(Map.of("done", action));
    });
  }

  /**
   * Share a video with the room (host only): the page plays it and sends it to the others through the call server.
   *
   * @param id the room's id
   * @param body {@code {"path": "/downloads/Film.mkv"}}
   * @return JSON envelope with {@code movie}: name, the link of the file, the link of the FFmpeg version, whether FFmpeg is there
   */
  public String shareMovie(String id, String body) {
    String path = text(JsonResponse.parse(body), "path");
    if (path == null) {
      throw new HttpStatusException(400, "\"path\" is required");
    }
    RoomService rooms = services.rooms();
    return guarded(() -> {
      hostOf(rooms, id);
      try {
        return JsonResponse.success(Map.of("movie", describe(services.movies().share(id, path))));
      } catch (IllegalArgumentException e) {
        throw new HttpStatusException(400, e.getMessage());
      }
    });
  }

  /**
   * Choose the subtitles of the shared movie (host only); the host's page sends them on to everyone.
   *
   * @param id the room's id
   * @param body {@code {"path": "/downloads/Film.srt"}}
   * @return JSON envelope with {@code url}, where the page reads them as WebVTT
   */
  public String shareSubtitles(String id, String body) {
    String path = text(JsonResponse.parse(body), "path");
    if (path == null) {
      throw new HttpStatusException(400, "\"path\" is required");
    }
    RoomService rooms = services.rooms();
    return guarded(() -> {
      hostOf(rooms, id);
      try {
        services.movies().shareSubtitles(id, path);
      } catch (IllegalArgumentException e) {
        throw new HttpStatusException(400, e.getMessage());
      }
      String token = services.movies().byRoom(id).orElseThrow().token();
      return JsonResponse.success(Map.of("url", "/movie/" + token + "/subs.vtt"));
    });
  }

  /**
   * The movie this node shares with the room (the host's browser asks, to play it).
   *
   * @param id the room's id
   * @return JSON envelope with {@code movie}, null when there is none or this node is not the host
   */
  public String movie(String id) {
    RoomService rooms = services.rooms();
    Room room = find(rooms, id);
    java.util.Optional<com.example.jtorrent.watchparty.MovieService.Shared> shared =
        room.isHost() ? services.movies().byRoom(id) : java.util.Optional.empty();
    Map<String, Object> out = new java.util.LinkedHashMap<>();
    out.put("movie", shared.map(this::describe).orElse(null));
    return JsonResponse.success(out);
  }

  /**
   * Stop sharing the movie (host only).
   *
   * @param id the room's id
   * @return JSON envelope
   */
  public String stopMovie(String id) {
    RoomService rooms = services.rooms();
    return guarded(() -> {
      hostOf(rooms, id);
      services.movies().stop(id);
      return JsonResponse.success(Map.of("stopped", true));
    });
  }

  private Room hostOf(RoomService rooms, String id) {
    Room room = find(rooms, id);
    if (!room.isHost()) {
      throw new HttpStatusException(403, "Only the host can share a movie");
    }
    return room;
  }

  private Map<String, Object> describe(com.example.jtorrent.watchparty.MovieService.Shared shared) {
    Map<String, Object> movie = new java.util.LinkedHashMap<>();
    movie.put("name", shared.name());
    movie.put("url", "/movie/" + shared.token());
    movie.put("mp4", "/movie/" + shared.token() + "/mp4");
    movie.put("ffmpeg", services.movies().canTranscode());
    return movie;
  }

  /**
   * Send a call signal (a WebRTC session description or candidates) to one member or to all.
   *
   * @param id the room's id
   * @param body {@code {"to": "<member id or *>", "data": "<text>"}}
   * @return JSON envelope
   */
  public String signal(String id, String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    String to = text(request, "to");
    String data = text(request, "data");
    if (to == null || data == null) {
      throw new HttpStatusException(400, "\"to\" and \"data\" are required");
    }
    RoomService rooms = services.rooms();
    return guarded(() -> {
      find(rooms, id);
      rooms.signal(id, to, data);
      return JsonResponse.success(Map.of("sent", true));
    });
  }

  /**
   * React in a room.
   *
   * @param id the room's id
   * @param body {@code {"emoji": "🎉"}}
   * @return JSON envelope
   */
  public String react(String id, String body) {
    String emoji = text(JsonResponse.parse(body), "emoji");
    if (emoji == null) {
      throw new HttpStatusException(400, "\"emoji\" is required");
    }
    RoomService rooms = services.rooms();
    return guarded(() -> {
      find(rooms, id).react(emoji);
      return JsonResponse.success(Map.of("sent", true));
    });
  }

  /**
   * Leave a room.
   *
   * @param id the room's id
   * @return JSON envelope
   */
  public String leave(String id) {
    if (!services.rooms().leave(id)) {
      throw new HttpStatusException(404, "You are not in that room");
    }
    return JsonResponse.success(Map.of("left", true));
  }

  /**
   * What the room watches together and where it is.
   *
   * @param id the room's id
   * @return JSON envelope: whether it plays, the position, the speed, whether the clock is in step and the policy
   */
  public String watch(String id) {
    return guarded(() -> JsonResponse.success(services.watchParties().snapshot(id)));
  }

  /**
   * Attach what the room watches (the host only): a link, magnet or hash that every member then streams.
   *
   * @param id the room's id
   * @param body {@code {"locator": "peernexus://...", "file": 0, "title": "Movie"}}
   * @return JSON envelope
   */
  public String attach(String id, String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    String locator = text(request, "locator");
    if (locator == null) {
      throw new HttpStatusException(400, "\"locator\" is required");
    }
    int file = 0;
    if (request.get("file") != null) {
      if (!(request.get("file") instanceof Number number) || number.intValue() < 0) {
        throw new HttpStatusException(400, "\"file\" must be the number of a file");
      }
      file = number.intValue();
    }
    int index = file;
    String title = text(request, "title");
    return guarded(() -> {
      services.watchParties().party(id).attach(locator, index, title);
      return JsonResponse.success(Map.of("attached", true));
    });
  }

  /**
   * React at the moment of the video (anybody in the room): everyone who watches this video in this room later sees it again
   * at that moment.
   *
   * @param id the room's id
   * @param body {@code {"emoji": "😂"}}
   * @return JSON envelope
   */
  public String reactAtMoment(String id, String body) {
    String emoji = text(JsonResponse.parse(body), "emoji");
    if (emoji == null) {
      throw new HttpStatusException(400, "\"emoji\" is required");
    }
    return guarded(() -> {
      services.watchParties().party(id).react(emoji);
      return JsonResponse.success(Map.of("reacted", true));
    });
  }

  /**
   * Suggest a video for the room's queue (anybody in the room).
   *
   * @param id the room's id
   * @param body {@code {"locator": "peernexus://...", "file": 0, "title": "Movie"}}
   * @return JSON envelope
   */
  public String queueAdd(String id, String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    String locator = text(request, "locator");
    if (locator == null) {
      throw new HttpStatusException(400, "\"locator\" is required");
    }
    int file = 0;
    if (request.get("file") != null) {
      if (!(request.get("file") instanceof Number number) || number.intValue() < 0) {
        throw new HttpStatusException(400, "\"file\" must be the number of a file");
      }
      file = number.intValue();
    }
    int index = file;
    String title = text(request, "title");
    return guarded(() -> {
      services.watchParties().party(id).queueAdd(locator, index, title);
      return JsonResponse.success(Map.of("suggested", true));
    });
  }

  /**
   * Vote for a queued video or take the vote back (anybody in the room).
   *
   * @param id the room's id
   * @param item the queued video's number
   * @param body {@code {"on": true}} (the default) or {@code {"on": false}}
   * @return JSON envelope
   */
  public String queueVote(String id, String item, String body) {
    Map<String, Object> request = body == null || body.isBlank() ? Map.of() : JsonResponse.parse(body);
    boolean on = !Boolean.FALSE.equals(request.get("on"));
    long number = itemNumber(item);
    return guarded(() -> {
      services.watchParties().party(id).queueVote(number, on);
      return JsonResponse.success(Map.of("voted", on));
    });
  }

  /**
   * Take a video out of the queue (the host only).
   *
   * @param id the room's id
   * @param item the queued video's number
   * @return JSON envelope
   */
  public String queueRemove(String id, String item) {
    long number = itemNumber(item);
    return guarded(() -> {
      services.watchParties().party(id).queueRemove(number);
      return JsonResponse.success(Map.of("removed", number));
    });
  }

  /**
   * Play the top voted video of the queue now (the host only).
   *
   * @param id the room's id
   * @return JSON envelope; {@code played} is false when the queue is empty
   */
  public String queueNext(String id) {
    return guarded(() -> JsonResponse.success(Map.of("played", services.watchParties().party(id).playNext())));
  }

  private static long itemNumber(String item) {
    try {
      return Long.parseLong(item);
    } catch (NumberFormatException e) {
      throw new HttpStatusException(400, "The queued video's number must be a whole number");
    }
  }

  /**
   * Give a command to the room's playback (the host only).
   *
   * @param id the room's id
   * @param command play, pause, seek, speed or policy
   * @param body {@code {"positionMs": 83456}}, {@code {"speed": 1.5}} or {@code {"policy": "PAUSE_ROOM"}}; empty for
   *     play and pause
   * @return JSON envelope
   */
  public String command(String id, String command, String body) {
    Map<String, Object> request = body == null || body.isBlank() ? Map.of() : JsonResponse.parse(body);
    return guarded(() -> {
      com.example.jtorrent.watchparty.WatchParty party = services.watchParties().party(id);
      switch (command) {
        case "play" -> party.play();
        case "pause" -> party.pause();
        case "seek" -> {
          if (!(request.get("positionMs") instanceof Number position) || position.longValue() < 0) {
            throw new HttpStatusException(400, "\"positionMs\" must be a position in milliseconds");
          }
          party.seek(position.longValue());
        }
        case "speed" -> {
          if (!(request.get("speed") instanceof Number speed)) {
            throw new HttpStatusException(400, "\"speed\" must be a number from 0.25 to 4");
          }
          party.speed(speed.doubleValue());
        }
        case "policy" -> {
          try {
            party.policy(com.example.jtorrent.watchparty.BufferingPolicy.valueOf(
                String.valueOf(request.get("policy")).toUpperCase(java.util.Locale.ROOT)));
          } catch (IllegalArgumentException e) {
            throw new HttpStatusException(400, "\"policy\" must be PAUSE_ROOM or LAGGARD_CATCHES_UP");
          }
        }
        default -> throw new HttpStatusException(404, "No such command");
      }
      return JsonResponse.success(Map.of("sent", true));
    });
  }

  private static Room find(RoomService rooms, String id) {
    return rooms.room(id).orElseThrow(() -> new HttpStatusException(404, "You are not in that room"));
  }

  private static String text(Map<String, Object> request, String key) {
    Object value = request.get(key);
    if (value == null) {
      return null;
    }
    if (!(value instanceof String text)) {
      throw new HttpStatusException(400, "\"" + key + "\" must be text");
    }
    return text.isBlank() ? null : text;
  }

  /** A room that cannot do what was asked is a conflict with the room's state, not a server fault. */
  private static String guarded(java.util.function.Supplier<String> action) {
    try {
      return action.get();
    } catch (RoomException e) {
      throw new HttpStatusException(409, e.getMessage());
    }
  }
}
