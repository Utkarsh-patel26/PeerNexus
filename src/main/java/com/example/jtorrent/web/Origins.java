package com.example.jtorrent.web;

import java.net.URI;
import java.util.Locale;

/**
 * Tells whether a request came from the page this daemon serves or from another site. A browser always sends the
 * {@code Origin} of the page that made a request; clients that are not browsers (curl, the command line, scripts) send
 * none and are not affected.
 */
final class Origins {

    private Origins() {
    }

    /**
     * For the REST API: the origin must be exactly the address the request was sent to.
     *
     * @param origin the {@code Origin} header, null when absent
     * @param host the {@code Host} header
     * @return true when there is no origin, or it is the same site
     */
    static boolean sameSite(String origin, String host) {
        if (origin == null) {
            return true;
        }
        URI uri = parse(origin);
        if (uri == null || host == null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        int defaultPort = scheme.equals("https") ? 443 : 80;
        int port = uri.getPort() == -1 ? defaultPort : uri.getPort();
        String[] parts = splitHost(host);
        int hostPort = parts[1].isEmpty() ? defaultPort : Integer.parseInt(parts[1]);
        return uri.getHost().equalsIgnoreCase(parts[0]) && port == hostPort;
    }

    /**
     * For the event stream, which listens on its own port: the origin must be on the same machine name, whatever the port.
     *
     * @param origin the {@code Origin} header, null when absent
     * @param host the {@code Host} header
     * @return true when there is no origin, or it names the same host
     */
    static boolean sameHost(String origin, String host) {
        if (origin == null) {
            return true;
        }
        URI uri = parse(origin);
        return uri != null && host != null && uri.getHost().equalsIgnoreCase(splitHost(host)[0]);
    }

    private static URI parse(String origin) {
        try {
            URI uri = URI.create(origin);
            return uri.getScheme() != null && uri.getHost() != null && (uri.getScheme().equals("http") || uri.getScheme().equals("https"))
                    ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Name and port of a {@code Host} header; the port is empty when there is none. */
    private static String[] splitHost(String host) {
        String h = host.trim();
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(']') < colon && h.substring(colon + 1).matches("[0-9]{1,5}")) {
            return new String[] {h.substring(0, colon), h.substring(colon + 1)};
        }
        return new String[] {h, ""};
    }
}
