package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Production code does not say it is unfinished, simulated or a stand-in. */
class NoPlaceholdersGuardTest {

    private static final Path MAIN_ROOT = Path.of("src", "main", "java");
    private static final String QUOTE = String.valueOf((char) 34);

    private static final List<Pattern> BANNED = List.of(
            word("TODO"),
            word("FIXME"),
            word("XXX"),
            word("HACK"),
            Pattern.compile("simplif", Pattern.CASE_INSENSITIVE),
            Pattern.compile("for now", Pattern.CASE_INSENSITIVE),
            // JavaFX's own setPlaceholder / getPlaceholder (the "no rows" text of a table) is the one legitimate use
            Pattern.compile("(?<![sg]et)placeholder", Pattern.CASE_INSENSITIVE),
            Pattern.compile("dummy", Pattern.CASE_INSENSITIVE),
            Pattern.compile("in production", Pattern.CASE_INSENSITIVE),
            Pattern.compile("would (normally|be)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("reserved for future", Pattern.CASE_INSENSITIVE),
            Pattern.compile("actual implementation", Pattern.CASE_INSENSITIVE),
            Pattern.compile("not implemented", Pattern.CASE_INSENSITIVE),
            Pattern.compile("simulat", Pattern.CASE_INSENSITIVE),
            Pattern.compile("yourusername", Pattern.CASE_INSENSITIVE),
            Pattern.compile("@SuppressWarnings[(]" + QUOTE + "unused" + QUOTE + "[)]"));

    private static Pattern word(String word) {
        return Pattern.compile("(?<![A-Za-z])" + word + "(?![A-Za-z])");
    }

    @Test
    void noProductionSourceContainsPlaceholderOrUnfinishedWording() throws IOException {
        List<String> hits = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(MAIN_ROOT)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                for (Pattern pattern : BANNED) {
                    Matcher matcher = pattern.matcher(text);
                    while (matcher.find()) {
                        int line = 1 + (int) text.substring(0, matcher.start()).chars().filter(c -> c == 10).count();
                        hits.add(MAIN_ROOT.relativize(file) + ":" + line + " -> " + matcher.group());
                    }
                }
            }
        }
        assertThat(hits).as("placeholder wording in src/main").isEmpty();
    }

    @Test
    void theGuardRecognisesTheWordsItBans() {
        assertThat(BANNED.stream().filter(p -> p.matcher("// TODO later").find()).count()).isEqualTo(1);
        assertThat(BANNED.stream().anyMatch(p -> p.matcher("in production this would be real").find())).isTrue();
        assertThat(BANNED.stream().anyMatch(p -> p.matcher("table.setPlaceholder(label)").find()))
                .as("JavaFX setPlaceholder is allowed").isFalse();
        assertThat(BANNED.stream().anyMatch(p -> p.matcher("a placeholder text").find())).isTrue();
    }
}
