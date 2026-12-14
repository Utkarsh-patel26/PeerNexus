package com.example.jtorrent.watchparty;

import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Holds back every message that arrives by a random 50 to 200 ms (from a fixed seed), in order as on a connection, so that
 * a test on the real clock sees the delays and the jitter of a real network.
 */
final class JitterChannel implements PartyChannel, AutoCloseable {

    private final PartyChannel inner;
    private final Random random;
    private final long min;
    private final long max;
    private final ScheduledExecutorService delayed = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "jitter");
        thread.setDaemon(true);
        return thread;
    });
    private long lastDelivery;

    JitterChannel(PartyChannel inner, long seed, long minMillis, long maxMillis) {
        this.inner = inner;
        this.random = new Random(seed);
        this.min = minMillis;
        this.max = maxMillis;
    }

    @Override
    public boolean isHost() {
        return inner.isHost();
    }

    @Override
    public byte[] myNodeId() {
        return inner.myNodeId();
    }

    @Override
    public byte[] hostNodeId() {
        return inner.hostNodeId();
    }

    @Override
    public void toAll(int type, byte[] body) {
        inner.toAll(type, body);
    }

    @Override
    public void toHost(int type, byte[] body) {
        inner.toHost(type, body);
    }

    @Override
    public boolean toMember(byte[] nodeId, int type, byte[] body) {
        return inner.toMember(nodeId, type, body);
    }

    private synchronized long nextDelay() {
        long now = System.nanoTime() / 1_000_000;
        long at = Math.max(now + min + random.nextInt((int) (max - min + 1)), lastDelivery);
        lastDelivery = at;
        return at - now;
    }

    @Override
    public void setReceiver(Receiver receiver) {
        inner.setReceiver(new Receiver() {
            @Override
            public void message(byte[] sender, int type, byte[] body, boolean direct) {
                delayed.schedule(() -> receiver.message(sender, type, body, direct), nextDelay(), TimeUnit.MILLISECONDS);
            }

            @Override
            public void memberReady(byte[] nodeId) {
                delayed.schedule(() -> receiver.memberReady(nodeId), nextDelay(), TimeUnit.MILLISECONDS);
            }

            @Override
            public void hostChanged(boolean iAmHost) {
                delayed.schedule(() -> receiver.hostChanged(iAmHost), nextDelay(), TimeUnit.MILLISECONDS);
            }
        });
    }

    @Override
    public void close() {
        delayed.shutdownNow();
    }
}
