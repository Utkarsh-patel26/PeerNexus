package com.example.jtorrent.dht;

import com.example.jtorrent.parser.BencodeParser;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Raw KRPC client on a loopback UDP socket, for talking to a {@link DhtNode} under test. */
final class KrpcTestClient implements AutoCloseable {

    static final byte[] CLIENT_ID = "-test-client-id-001".getBytes();

    private final DatagramSocket socket;
    private int txn = 0;

    KrpcTestClient() throws Exception {
        socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        socket.setSoTimeout(5_000);
    }

    int port() {
        return socket.getLocalPort();
    }

    static InetSocketAddress addressOf(DhtNode node) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), node.getPort());
    }

    /** Send a query and return the whole reply dictionary (a response or an error). */
    @SuppressWarnings("unchecked")
    Map<String, Object> call(DhtNode node, String method, Map<String, Object> args) throws Exception {
        Map<String, Object> arguments = new HashMap<>(args);
        arguments.putIfAbsent("id", CLIENT_ID);
        Map<String, Object> message = new HashMap<>();
        byte[] t = new byte[] {(byte) (++txn >> 8), (byte) txn};
        message.put("t", t);
        message.put("y", "q");
        message.put("q", method);
        message.put("a", arguments);
        byte[] out = BencodeParser.encode(message);
        socket.send(new DatagramPacket(out, out.length, addressOf(node)));

        byte[] buffer = new byte[8192];
        DatagramPacket in = new DatagramPacket(buffer, buffer.length);
        socket.receive(in);
        return (Map<String, Object>) new BencodeParser(Arrays.copyOf(buffer, in.getLength())).parse();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> reply(Map<String, Object> message) {
        return (Map<String, Object>) message.get("r");
    }

    static String type(Map<String, Object> message) {
        return new String((byte[]) message.get("y"));
    }

    static long errorCode(Map<String, Object> message) {
        return (Long) ((List<?>) message.get("e")).get(0);
    }

    /** Compact 6-byte peers of a get_peers reply as "ip:port" strings. */
    static List<String> peers(Map<String, Object> message) {
        List<String> result = new ArrayList<>();
        Object values = reply(message).get("values");
        if (values instanceof List<?> list) {
            for (Object value : list) {
                byte[] b = (byte[]) value;
                result.add((b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + "." + (b[3] & 0xFF)
                        + ":" + (((b[4] & 0xFF) << 8) | (b[5] & 0xFF)));
            }
        }
        return result;
    }

    @Override
    public void close() {
        socket.close();
    }
}
