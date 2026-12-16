package com.example.jtorrent.web;

import java.util.List;

/** The value that follows an option on the command line. */
final class LaunchOptionsValue {

    private LaunchOptionsValue() {
    }

    /**
     * The value after an option.
     *
     * @param args the command line
     * @param option the option, for example {@code --bind}
     * @return the value, null when the option is absent or last
     */
    static String of(List<String> args, String option) {
        int at = args.indexOf(option);
        return at >= 0 && at + 1 < args.size() ? args.get(at + 1) : null;
    }
}
