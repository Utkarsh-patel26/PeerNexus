package com.example.jtorrent.util;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** The version this build was made from (written into the jar by Maven). */
public final class BuildInfo {

    private static final String VERSION = read();

    private BuildInfo() {
    }

    private static String read() {
        try (InputStream in = BuildInfo.class.getResourceAsStream("/build.properties")) {
            if (in == null) {
                return "unknown";
            }
            Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("version", "unknown");
        } catch (IOException e) {
            return "unknown";
        }
    }

    /**
     * The project version, for example {@code 1.0.0-SNAPSHOT}.
     *
     * @return version, or "unknown" if the build did not record one
     */
    public static String version() {
        return VERSION;
    }
}
