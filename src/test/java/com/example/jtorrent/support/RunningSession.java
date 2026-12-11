package com.example.jtorrent.support;

import com.example.jtorrent.core.TorrentSession;

/** A session started on its own thread; closing it stops the session and waits until it has let go of its files. */
public final class RunningSession implements AutoCloseable {

    public final TorrentSession session;
    private final Thread thread;
    private volatile Throwable failure;

    public RunningSession(TorrentSession session) {
        this.session = session;
        this.thread = new Thread(() -> {
            try {
                session.start();
            } catch (Exception e) {
                failure = e;
            }
        }, "session-runner");
        thread.setDaemon(true);
        thread.start();
    }

    /** The exception that ended the session, or null. */
    public Throwable failure() {
        return failure;
    }

    @Override
    public void close() throws InterruptedException {
        session.stop();
        thread.join(30_000);
    }
}
