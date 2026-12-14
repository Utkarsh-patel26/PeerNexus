package com.example.jtorrent.support.nat;

import com.example.jtorrent.net.TcpDialer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A TCP connection in memory: two sockets whose streams are the other's. */
final class EmulatedSocket extends Socket {

    /** The two ends of one connection. */
    record Pair(EmulatedSocket first, EmulatedSocket second) {
    }

    private static final byte[] END = new byte[0];

    /** A one-way byte pipe. */
    private static final class Pipe {
        final LinkedBlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();
        volatile boolean closed;
    }

    private final Pipe in;
    private final Pipe out;
    private final InetSocketAddress remote;
    private final InetSocketAddress local;
    private volatile boolean closedHere;
    private volatile int timeoutMillis;
    private byte[] current = new byte[0];
    private int position;

    private EmulatedSocket(Pipe in, Pipe out, InetSocketAddress remote, InetSocketAddress local) {
        this.in = in;
        this.out = out;
        this.remote = remote;
        this.local = local;
    }

    static Pair pair(InetSocketAddress firstSeenBySecond, InetSocketAddress secondSeenByFirst,
            InetSocketAddress firstLocal, InetSocketAddress secondLocal) {
        Pipe ab = new Pipe();
        Pipe ba = new Pipe();
        return new Pair(new EmulatedSocket(ba, ab, secondSeenByFirst, firstLocal),
                new EmulatedSocket(ab, ba, firstSeenBySecond, secondLocal));
    }

    @Override
    public InputStream getInputStream() {
        return new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) {
                    return 0;
                }
                while (position >= current.length) {
                    if (closedHere) {
                        throw new IOException("Socket closed");
                    }
                    try {
                        byte[] next = timeoutMillis > 0 ? in.chunks.poll(timeoutMillis, TimeUnit.MILLISECONDS)
                                : in.chunks.take();
                        if (next == null) {
                            throw new java.net.SocketTimeoutException("Read timed out");
                        }
                        if (next == END) {
                            in.chunks.add(END);
                            return -1;
                        }
                        current = next;
                        position = 0;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted", e);
                    }
                }
                int n = Math.min(len, current.length - position);
                System.arraycopy(current, position, b, off, n);
                position += n;
                return n;
            }
        };
    }

    @Override
    public OutputStream getOutputStream() {
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (closedHere || out.closed) {
                    throw new IOException("Socket closed");
                }
                out.chunks.add(java.util.Arrays.copyOfRange(b, off, off + len));
            }
        };
    }

    @Override
    public void setSoTimeout(int timeout) {
        this.timeoutMillis = timeout;
    }

    @Override
    public int getSoTimeout() {
        return timeoutMillis;
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public boolean isClosed() {
        return closedHere;
    }

    @Override
    public SocketAddress getRemoteSocketAddress() {
        return remote;
    }

    @Override
    public java.net.InetAddress getInetAddress() {
        return remote.getAddress();
    }

    @Override
    public int getPort() {
        return remote.getPort();
    }

    @Override
    public int getLocalPort() {
        return local.getPort();
    }

    @Override
    public SocketAddress getLocalSocketAddress() {
        return local;
    }

    @Override
    public void setTcpNoDelay(boolean on) {
        // nothing to tune
    }

    @Override
    public void setKeepAlive(boolean on) {
        // nothing to tune
    }

    @Override
    public synchronized void close() {
        if (!closedHere) {
            closedHere = true;
            out.closed = true;
            out.chunks.add(END);
            in.chunks.add(END);
        }
    }

    /** A socket that opens its connection through the emulated network when connect is called. */
    static final class Unconnected extends Socket {
        private final TcpDialer dialer;
        private final int localPort;
        private EmulatedSocket connection;

        Unconnected(TcpDialer dialer, int localPort) {
            this.dialer = dialer;
            this.localPort = localPort;
        }

        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            connection = (EmulatedSocket) dialer.dial(localPort, (InetSocketAddress) endpoint, timeout);
        }

        @Override
        public void connect(SocketAddress endpoint) throws IOException {
            connect(endpoint, 10_000);
        }

        @Override
        public InputStream getInputStream() {
            return connection.getInputStream();
        }

        @Override
        public OutputStream getOutputStream() {
            return connection.getOutputStream();
        }

        @Override
        public void setSoTimeout(int timeout) {
            if (connection != null) {
                connection.setSoTimeout(timeout);
            }
        }

        @Override
        public boolean isConnected() {
            return connection != null;
        }

        @Override
        public boolean isClosed() {
            return connection != null && connection.isClosed();
        }

        @Override
        public void setTcpNoDelay(boolean on) {
            // nothing to tune
        }

        @Override
        public void setKeepAlive(boolean on) {
            // nothing to tune
        }

        @Override
        public SocketAddress getRemoteSocketAddress() {
            return connection == null ? null : connection.getRemoteSocketAddress();
        }

        @Override
        public synchronized void close() throws IOException {
            if (connection != null) {
                connection.close();
            }
        }
    }
}
