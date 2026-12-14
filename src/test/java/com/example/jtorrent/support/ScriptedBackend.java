package com.example.jtorrent.support;

import com.example.jtorrent.player.PlayerBackend;
import com.example.jtorrent.player.PlayerEvent;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.player.Track;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** A player that does nothing but remember what it was asked, and say what the test tells it to say. */
public class ScriptedBackend implements PlayerBackend {

  /** What was asked, in order, as text such as {@code "seek 50000"}. */
  public final List<String> calls = new CopyOnWriteArrayList<>();
  public volatile PlayerState state = PlayerState.IDLE;
  public volatile long position;
  public volatile long duration = -1;
  public volatile boolean buffering;
  /** Runs when a seek is asked for, before the call is recorded. */
  public volatile Runnable onSeek = () -> { };
  private final List<Consumer<PlayerEvent>> listeners = new CopyOnWriteArrayList<>();

  @Override
  public String name() {
    return "scripted";
  }

  @Override
  public void load(String url, long startMillis) throws PlayerException {
    calls.add("load " + url + " " + startMillis);
    state = PlayerState.PAUSED;
  }

  @Override
  public void play() {
    calls.add("play");
    state = PlayerState.PLAYING;
  }

  @Override
  public void pause() {
    calls.add("pause");
    state = PlayerState.PAUSED;
  }

  @Override
  public void seek(long positionMillis) {
    onSeek.run();
    calls.add("seek " + positionMillis);
    position = positionMillis;
  }

  @Override
  public void seekAndPlay(long positionMillis) {
    onSeek.run();
    calls.add("seekAndPlay " + positionMillis);
    position = positionMillis;
    state = PlayerState.PLAYING;
  }

  @Override
  public void setSpeed(double speed) {
    calls.add("speed " + speed);
  }

  @Override
  public void setVolume(int percent) {
    calls.add("volume " + percent);
  }

  @Override
  public long positionMillis() {
    return position;
  }

  @Override
  public long durationMillis() {
    return duration;
  }

  @Override
  public PlayerState state() {
    return state;
  }

  @Override
  public boolean isBuffering() {
    return buffering;
  }

  @Override
  public List<Track> audioTracks() {
    return List.of();
  }

  @Override
  public List<Track> subtitleTracks() {
    return List.of();
  }

  @Override
  public void selectAudio(int id) {
    calls.add("audio " + id);
  }

  @Override
  public void selectSubtitle(int id) {
    calls.add("subtitle " + id);
  }

  @Override
  public void addSubtitle(String locator, String title) {
    calls.add("addSubtitle " + locator + " " + title);
  }

  @Override
  public void offerSubtitle(String locator, String title) {
    calls.add("offerSubtitle " + locator + " " + title);
  }

  @Override
  public Runnable subscribe(Consumer<PlayerEvent> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  /**
   * Send an event to the listeners.
   *
   * @param event the event
   */
  public void emit(PlayerEvent event) {
    listeners.forEach(listener -> listener.accept(event));
  }

  @Override
  public void close() {
    calls.add("close");
  }
}
