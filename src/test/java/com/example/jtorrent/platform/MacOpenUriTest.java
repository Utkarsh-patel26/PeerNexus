package com.example.jtorrent.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MacOpenUriTest {

    @Test
    void whereTheSystemHasNoOpenLinkEventItSaysSoInsteadOfFailing() {
        List<String> links = new ArrayList<>();

        boolean installed = MacOpenUri.install(links::add);

        boolean mac = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac");
        assertThat(installed && !mac).as("only macOS has the event").isFalse();
        assertThat(links).isEmpty();
    }
}
