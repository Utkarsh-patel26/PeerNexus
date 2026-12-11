package com.example.jtorrent.cli;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * The options every mode shares: the config file and the settings the command line may override for this run only (they
 * are not saved back unless the user saves settings).
 */
public final class LaunchOptions {

    private static final long KB = 1024;

    private LaunchOptions() {
    }

    /**
     * The config file named by {@code --config} or {@code -c}.
     *
     * @param args the options
     * @return the file, the default config file if none was named
     */
    public static Path configFile(List<String> args) {
        for (int i = 0; i < args.size() - 1; i++) {
            if (args.get(i).equals("--config") || args.get(i).equals("-c")) {
                return Paths.get(args.get(i + 1));
            }
        }
        return ConfigStore.DEFAULT_FILE;
    }

    /**
     * Apply the overriding options to a config.
     *
     * @param config settings to change
     * @param args the options, already checked by {@link Cli#check}
     */
    public static void apply(Config config, List<String> args) {
        for (int i = 0; i < args.size(); i++) {
            String option = args.get(i);
            switch (option) {
                case "-o", "--output", "--download-dir" -> config.setDownloadDirectory(args.get(++i));
                case "--max-upload" -> config.setMaxUploadBytesPerSec(Long.parseLong(args.get(++i)) * KB);
                case "--max-download" -> config.setMaxDownloadBytesPerSec(Long.parseLong(args.get(++i)) * KB);
                case "--stream-port" -> config.setStreamPort(Integer.parseInt(args.get(++i)));
                case "--port" -> config.setWebPort(Integer.parseInt(args.get(++i)));
                case "--ws-port" -> config.setWebSocketPort(Integer.parseInt(args.get(++i)));
                case "--password" -> config.setWebPassword(args.get(++i));
                case "--verbose", "-v" -> config.setLogLevel("DEBUG");
                case "--config", "-c" -> i++;
                default -> {
                    // not a launch option
                }
            }
        }
    }
}
