package com.example.jtorrent.support;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A UPnP Internet Gateway Device on loopback: answers SSDP M-SEARCH on a UDP port, serves the device description over
 * HTTP and records every SOAP action sent to its WANIPConnection control URL.
 */
public final class FakeIgdGateway implements AutoCloseable {

    /** One SOAP call: the action name and the arguments of the request. */
    public record Call(String action, String externalPort, String protocol, String internalPort,
            String internalClient, String leaseDuration) {
        @Override
        public String toString() {
            return action + " " + protocol + " ext=" + externalPort + " int=" + internalPort + " client="
                    + internalClient + " lease=" + leaseDuration;
        }
    }

    private static final String SERVICE = "urn:schemas-upnp-org:service:WANIPConnection:1";

    private final DatagramSocket ssdp;
    private final HttpServer http;
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final List<String> searches = new CopyOnWriteArrayList<>();
    private final Thread ssdpThread;
    private volatile boolean refuseMappings;

    public FakeIgdGateway() throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        http = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        http.createContext("/desc.xml", exchange -> {
            String xml = "<?xml version=\"1.0\"?><root><device><serviceList><service><serviceType>" + SERVICE
                    + "</serviceType><controlURL>/ctl</controlURL></service></serviceList></device></root>";
            byte[] body = xml.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.createContext("/ctl", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String action = exchange.getRequestHeaders().getFirst("SOAPAction");
            action = action.substring(action.indexOf('#') + 1, action.length() - 1);
            calls.add(new Call(action, field(body, "NewExternalPort"), field(body, "NewProtocol"),
                    field(body, "NewInternalPort"), field(body, "NewInternalClient"), field(body, "NewLeaseDuration")));
            boolean refuse = refuseMappings && action.equals("AddPortMapping");
            String reply = action.equals("GetExternalIPAddress")
                    ? "<s:Envelope><s:Body><u:GetExternalIPAddressResponse><NewExternalIPAddress>203.0.113.9"
                            + "</NewExternalIPAddress></u:GetExternalIPAddressResponse></s:Body></s:Envelope>"
                    : "<s:Envelope><s:Body/></s:Envelope>";
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(refuse ? 500 : 200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        http.start();
        ssdp = new DatagramSocket(new InetSocketAddress(loopback, 0));
        ssdpThread = new Thread(this::serveSsdp, "fake-igd-ssdp");
        ssdpThread.setDaemon(true);
        ssdpThread.start();
    }

    private static String field(String body, String name) {
        Matcher matcher = Pattern.compile("<" + name + ">([^<]*)</" + name + ">").matcher(body);
        return matcher.find() ? matcher.group(1) : null;
    }

    private void serveSsdp() {
        byte[] buffer = new byte[2048];
        while (!ssdp.isClosed()) {
            try {
                DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                ssdp.receive(request);
                searches.add(new String(request.getData(), 0, request.getLength(), StandardCharsets.UTF_8));
                String reply = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=120\r\nLOCATION: http://127.0.0.1:"
                        + http.getAddress().getPort() + "/desc.xml\r\nST: urn:schemas-upnp-org:device:"
                        + "InternetGatewayDevice:1\r\n\r\n";
                byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                ssdp.send(new DatagramPacket(bytes, bytes.length, request.getSocketAddress()));
            } catch (IOException e) {
                return;
            }
        }
    }

    /** Where to send the SSDP search. */
    public int ssdpPort() {
        return ssdp.getLocalPort();
    }

    /** Every SOAP action received, in order. */
    public List<Call> calls() {
        return calls;
    }

    /** The calls of one action. */
    public List<Call> calls(String action) {
        return calls.stream().filter(c -> c.action().equals(action)).toList();
    }

    public List<String> searches() {
        return searches;
    }

    /** Answer AddPortMapping with HTTP 500 (a gateway that refuses the mapping). */
    public void refuseMappings() {
        refuseMappings = true;
    }

    @Override
    public void close() {
        ssdp.close();
        http.stop(0);
    }
}
