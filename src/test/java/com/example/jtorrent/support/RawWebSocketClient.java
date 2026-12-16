package com.example.jtorrent.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Minimal RFC 6455 client: performs the upgrade handshake and reads unmasked server text frames.
 */
public final class RawWebSocketClient implements AutoCloseable {

    private final Socket socket = new Socket();
    private InputStream in;

    public RawWebSocketClient(int port, int readTimeoutMillis) throws IOException {
        socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
        socket.setSoTimeout(readTimeoutMillis);
        in = socket.getInputStream();
        String key = Base64.getEncoder().encodeToString("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        String request = "GET /ws HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n"
                + "Authorization: Basic YWRtaW46YWRtaW4=\r\n"
                + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();

        ByteArrayOutputStream header = new ByteArrayOutputStream();
        while (!endsWithBlankLine(header.toByteArray())) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("connection closed during handshake");
            }
            header.write(b);
        }
        String response = header.toString(StandardCharsets.UTF_8);
        if (!response.startsWith("HTTP/1.1 101")) {
            throw new IOException("upgrade refused: " + response);
        }
    }

    private static boolean endsWithBlankLine(byte[] bytes) {
        int n = bytes.length;
        return n >= 4 && bytes[n - 4] == '\r' && bytes[n - 3] == '\n' && bytes[n - 2] == '\r'
                && bytes[n - 1] == '\n';
    }

    /**
     * Read the next text frame.
     *
     * @return payload text
     * @throws IOException on timeout or closed connection
     */
    public String readTextFrame() throws IOException {
        int first = in.read();
        int second = in.read();
        if (first < 0 || second < 0) {
            throw new IOException("connection closed");
        }
        long length = second & 0x7F;
        if (length == 126) {
            length = (in.read() << 8) | in.read();
        } else if (length == 127) {
            length = 0;
            for (int i = 0; i < 8; i++) {
                length = (length << 8) | in.read();
            }
        }
        byte[] payload = in.readNBytes((int) length);
        return new String(payload, StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
