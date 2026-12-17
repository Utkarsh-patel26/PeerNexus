package com.example.jtorrent.watchparty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Stands in for FFmpeg in tests: writes the arguments it was given to the output, then (if asked) keeps writing. */
public final class FakeFfmpeg {

    private FakeFfmpeg() {
    }

    /**
     * Entry point.
     *
     * @param args what the caller passed to "ffmpeg"
     * @throws IOException if writing fails
     */
    public static void main(String[] args) throws IOException {
        if (Arrays.asList(args).contains("-fail")) {
            System.err.println("boom: no such codec");
            System.exit(3);
        }
        java.util.List<String> given = Arrays.asList(args);
        int refused = given.indexOf("-refuse-encoder");
        int chosen = given.indexOf("-c:v");
        if (refused >= 0 && chosen >= 0 && given.get(refused + 1).equals(given.get(chosen + 1))) {
            System.err.println("Unknown encoder '" + given.get(chosen + 1) + "'");
            System.exit(1);
        }
        System.out.write(("FAKEMP4 " + String.join(" ", args)).getBytes(StandardCharsets.UTF_8));
        System.out.flush();
        if (Arrays.asList(args).contains("-forever")) {
            while (true) {
                System.out.write('.');
                System.out.flush();
                java.util.concurrent.locks.LockSupport.parkNanos(50_000_000L);
                if (Thread.interrupted()) {
                    return;
                }
            }
        }
    }
}
