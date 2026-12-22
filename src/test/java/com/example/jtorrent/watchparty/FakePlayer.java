package com.example.jtorrent.watchparty;

import com.example.jtorrent.player.PlayerBackend;
import com.example.jtorrent.player.PlayerEvent;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.player.Track;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * A player that plays nothing and keeps a position: it moves with the time of a clock the test gives it, at the speed it
 * was told, times a rate error of its own (a crystal that is a little fast or slow, which is what makes real players
 * drift apart).
 */
final class FakePlayer implements PlayerBackend {

    private final LongSupplier trueTime;
    private final double rate;
    private final AtomicInteger seeks = new AtomicInteger();
    private PlayerState state = PlayerState.PAUSED;
    private double speed = 1.0;
    private double position;
    private long updatedAt;
    private volatile boolean buffering;

    /**
     * @param trueTime the real time, the same for every player of a test
     * @param rateError the error of this player's clock, 0.01 for one per cent fast
     */
    FakePlayer(LongSupplier trueTime, double rateError) {
        this.trueTime = trueTime;
        this.rate = 1.0 + rateError;
        this.updatedAt = trueTime.getAsLong();
    }

    private synchronized void advance() {
        long now = trueTime.getAsLong();
        if (state == PlayerState.PLAYING && !buffering) {
            position += (now - updatedAt) * speed * rate;
        }
        updatedAt = now;
    }

    void setBuffering(boolean value) {
        advance();
        buffering = value;
    }

    int seeks() {
        return seeks.get();
    }

    public synchronized double speed() {
        return speed;
    }

    @Override
    public String name() {
        return "fake";
    }

    @Override
    public synchronized void load(String url, long startMillis) {
        advance();
        position = startMillis;
        state = PlayerState.PAUSED;
    }

    @Override
    public synchronized void play() {
        advance();
        state = PlayerState.PLAYING;
    }

    @Override
    public synchronized void pause() {
        advance();
        state = PlayerState.PAUSED;
    }

    @Override
    public synchronized void seek(long positionMillis) {
        advance();
        position = positionMillis;
        seeks.incrementAndGet();
    }

    @Override
    public synchronized void seekAndPlay(long positionMillis) {
        seek(positionMillis);
        play();
    }

    @Override
    public synchronized void setSpeed(double value) {
        advance();
        speed = value;
    }

    @Override
    public void setVolume(int percent) {
        // not played
    }

    @Override
    public synchronized long positionMillis() {
        advance();
        return Math.round(position);
    }

    @Override
    public long durationMillis() {
        return 3_600_000;
    }

    @Override
    public synchronized PlayerState state() {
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
    public void selectAudio(int id) throws PlayerException {
        throw new PlayerException("not played");
    }

    @Override
    public void selectSubtitle(int id) throws PlayerException {
        throw new PlayerException("not played");
    }

    @Override
    public void addSubtitle(String locator, String title) {
        // not played
    }

    @Override
    public void offerSubtitle(String locator, String title) {
        // not played
    }

    @Override
    public Runnable subscribe(Consumer<PlayerEvent> listener) {
        return () -> { };
    }

    @Override
    public void close() {
        // nothing to release
    }
}
