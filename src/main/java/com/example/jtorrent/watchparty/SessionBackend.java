package com.example.jtorrent.watchparty;

import com.example.jtorrent.player.PlaybackSession;
import com.example.jtorrent.player.PlayerBackend;
import com.example.jtorrent.player.PlayerEvent;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.player.Track;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The player of the moment as a {@link PlayerBackend} for a watch party. A seek goes through the playback session, not to
 * the player, so that the download is moved to the new position first: a party member that drifts and is moved by the
 * party must not wait for data that nobody asked for.
 */
public final class SessionBackend implements PlayerBackend {

  private final Supplier<PlaybackSession> sessions;

  /**
   * Follow the session that plays.
   *
   * @param sessions gives the current playback session, or null when nothing plays
   */
  public SessionBackend(Supplier<PlaybackSession> sessions) {
    this.sessions = sessions;
  }

  private PlaybackSession session() throws PlayerException {
    PlaybackSession session = sessions.get();
    if (session == null) {
      throw new PlayerException("Nothing is playing");
    }
    return session;
  }

  /**
   * The player underneath, or null when nothing is open (what a party asks before it has anything to follow).
   *
   * @return this, or null
   */
  public SessionBackend backendOrNull() {
    return isOpen() ? this : null;
  }

  private PlayerBackend backend() {
    PlaybackSession session = sessions.get();
    return session == null ? null : session.backend();
  }

  /**
   * Whether a session is open.
   *
   * @return true if something plays or is ready to
   */
  public boolean isOpen() {
    return sessions.get() != null;
  }

  @Override
  public String name() {
    PlayerBackend backend = backend();
    return backend == null ? "none" : backend.name();
  }

  @Override
  public void load(String url, long startMillis) throws PlayerException {
    throw new PlayerException("A watch party opens its file through the player service");
  }

  @Override
  public void play() throws PlayerException {
    session().play();
  }

  @Override
  public void pause() throws PlayerException {
    session().pause();
  }

  @Override
  public void seek(long positionMillis) throws PlayerException {
    session().seek(positionMillis);
  }

  @Override
  public void seekAndPlay(long positionMillis) throws PlayerException {
    session().seekAndPlay(positionMillis);
  }

  @Override
  public void setSpeed(double speed) throws PlayerException {
    PlayerBackend backend = backend();
    if (backend == null) {
      throw new PlayerException("Nothing is playing");
    }
    backend.setSpeed(speed);
  }

  @Override
  public void setVolume(int percent) throws PlayerException {
    PlayerBackend backend = backend();
    if (backend == null) {
      throw new PlayerException("Nothing is playing");
    }
    backend.setVolume(percent);
  }

  @Override
  public long positionMillis() {
    PlayerBackend backend = backend();
    return backend == null ? 0 : backend.positionMillis();
  }

  @Override
  public long durationMillis() {
    PlayerBackend backend = backend();
    return backend == null ? -1 : backend.durationMillis();
  }

  @Override
  public PlayerState state() {
    PlayerBackend backend = backend();
    return backend == null ? PlayerState.IDLE : backend.state();
  }

  @Override
  public boolean isBuffering() {
    PlayerBackend backend = backend();
    return backend != null && backend.isBuffering();
  }

  @Override
  public List<Track> audioTracks() {
    PlayerBackend backend = backend();
    return backend == null ? List.of() : backend.audioTracks();
  }

  @Override
  public List<Track> subtitleTracks() {
    PlayerBackend backend = backend();
    return backend == null ? List.of() : backend.subtitleTracks();
  }

  @Override
  public void selectAudio(int id) throws PlayerException {
    PlayerBackend backend = backend();
    if (backend == null) {
      throw new PlayerException("Nothing is playing");
    }
    backend.selectAudio(id);
  }

  @Override
  public void selectSubtitle(int id) throws PlayerException {
    PlayerBackend backend = backend();
    if (backend == null) {
      throw new PlayerException("Nothing is playing");
    }
    backend.selectSubtitle(id);
  }

  @Override
  public void addSubtitle(String locator, String title) throws PlayerException {
    PlayerBackend backend = backend();
    if (backend == null) {
      throw new PlayerException("Nothing is playing");
    }
    backend.addSubtitle(locator, title);
  }

  @Override
  public void offerSubtitle(String locator, String title) throws PlayerException {
    PlayerBackend backend = backend();
    if (backend == null) {
      throw new PlayerException("Nothing is playing");
    }
    backend.offerSubtitle(locator, title);
  }

  @Override
  public Runnable subscribe(Consumer<PlayerEvent> listener) {
    PlayerBackend backend = backend();
    return backend == null ? () -> { } : backend.subscribe(listener);
  }

  @Override
  public void close() {
    // the player service owns the session
  }
}
