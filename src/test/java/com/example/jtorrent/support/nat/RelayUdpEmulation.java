package com.example.jtorrent.support.nat;

import com.example.jtorrent.net.DatagramLink;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** The relay's UDP answer on an emulated public node: it tells a datagram's sender the address it came from. */
public final class RelayUdpEmulation implements AutoCloseable {

    private final DatagramLink link;
    private final Thread thread;

    public RelayUdpEmulation(DatagramLink link) {
        this.link = link;
        this.thread = new Thread(this::serve, "relay-udp-emulation");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    private void serve() {
        byte[] request = "PNXD".getBytes(StandardCharsets.US_ASCII);
        byte[] reply = "PNXR".getBytes(StandardCharsets.US_ASCII);
        try {
            while (true) {
                DatagramLink.Received received = link.receive();
                if (received == null) {
                    return;
                }
                if (received.length() < 32 || !Arrays.equals(received.data(), 0, 4, request, 0, 4)) {
                    continue;
                }
                byte[] ip = received.from().getAddress().getAddress();
                byte[] answer = ByteBuffer.allocate(4 + 8 + 1 + ip.length + 2).put(reply).put(received.data(), 4, 8)
                        .put((byte) ip.length).put(ip).putShort((short) received.from().getPort()).array();
                link.send(answer, received.from());
            }
        } catch (IOException e) {
            // closed
        }
    }

    public int port() {
        return link.localPort();
    }

    @Override
    public void close() {
        link.close();
    }
}
