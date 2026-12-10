package com.example.jtorrent.dht;

import java.io.IOException;

/**
 * A KRPC error reply ({@code y: "e"}) from a remote node, e.g. 201 Generic Error,
 * 203 Protocol Error (bad token), 204 Method Unknown.
 */
public class KrpcException extends IOException {

    private static final long serialVersionUID = 1L;

    private final int code;

    public KrpcException(int code, String message) {
        super("KRPC error " + code + ": " + message);
        this.code = code;
    }

    /**
     * Error code sent by the remote node.
     *
     * @return KRPC error code
     */
    public int getCode() {
        return code;
    }
}
