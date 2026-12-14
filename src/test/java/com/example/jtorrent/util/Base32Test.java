package com.example.jtorrent.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.jupiter.api.Test;

class Base32Test {

    @Test
    void matchesTheRfc4648Vectors() {
        String[][] vectors = {{"", ""}, {"f", "my"}, {"fo", "mzxq"}, {"foo", "mzxw6"}, {"foob", "mzxw6yq"},
            {"fooba", "mzxw6ytb"}, {"foobar", "mzxw6ytboi"}};
        for (String[] v : vectors) {
            assertThat(Base32.encode(v[0].getBytes(StandardCharsets.US_ASCII))).as(v[0]).isEqualTo(v[1]);
            assertThat(Base32.decode(v[1])).as(v[1]).isEqualTo(v[0].getBytes(StandardCharsets.US_ASCII));
        }
    }

    @Test
    void roundTripsRandomBytesOfEveryLengthAndAcceptsUpperCaseAndPadding() {
        Random random = new Random(5);
        for (int length = 0; length < 70; length++) {
            byte[] data = new byte[length];
            random.nextBytes(data);
            String text = Base32.encode(data);
            assertThat(Base32.decode(text)).isEqualTo(data);
            assertThat(Base32.decode(text.toUpperCase())).isEqualTo(data);
        }
        assertThat(Base32.decode("MZXW6YQ=")).isEqualTo("foob".getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void rejectsWhatIsNotBase32() {
        for (String bad : new String[] {"mzxw1", "mz xw", "mzxw6yq=a", "m", "mzx", "mzxw6-yq"}) {
            assertThatThrownBy(() -> Base32.decode(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
