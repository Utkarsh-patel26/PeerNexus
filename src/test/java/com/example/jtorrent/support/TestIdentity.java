package com.example.jtorrent.support;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

/** The identity of a test's sender: the NodeId its links name and the key its Noise handshakes prove. */
public final class TestIdentity {

    private TestIdentity() {
    }

    /**
     * The sender's identity, the same every time for one folder.
     *
     * @param tempDir the test's folder
     * @return the identity kept in {@code tempDir/sender-identity}
     */
    public static NodeIdentity sender(Path tempDir) {
        try {
            return new IdentityStore(tempDir.resolve("sender-identity")).loadOrCreate();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
