package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FileChoiceTest {

    private static BitSet bits(int... indexes) {
        BitSet set = new BitSet();
        for (int i : indexes) {
            set.set(i);
        }
        return set;
    }

    @Test
    void emptyOrAllMeansEveryFile() {
        assertThat(FileChoice.parse("", 4)).isEqualTo(bits(0, 1, 2, 3));
        assertThat(FileChoice.parse("  ", 4)).isEqualTo(bits(0, 1, 2, 3));
        assertThat(FileChoice.parse("ALL", 4)).isEqualTo(bits(0, 1, 2, 3));
        assertThat(FileChoice.parse(null, 2)).isEqualTo(bits(0, 1));
    }

    @Test
    void numbersAndRangesCountFromOne() {
        assertThat(FileChoice.parse("1,3-4", 5)).isEqualTo(bits(0, 2, 3));
        assertThat(FileChoice.parse(" 2 , 2 , 5 ", 5)).isEqualTo(bits(1, 4));
        assertThat(FileChoice.parse("1-5", 5)).isEqualTo(bits(0, 1, 2, 3, 4));
    }

    @ParameterizedTest
    @CsvSource({"0,numbers start at 1", "6,this torrent has 5 files", "3-9,this torrent has 5 files",
        "4-2,is backwards", "x,is not a file number", "1;2,is not a file number", "-3,is not a file number",
        "1-,is not a file number", "99999999999999999999,is not a file number", "'1,,',is not a file number"})
    void somethingThatIsNotAFileIsRefusedWithTheReason(String text, String reason) {
        assertThatThrownBy(() -> FileChoice.parse(text, 5)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(reason);
    }

    @Test
    void aHugeRangeIsRefusedWithoutBuildingIt() {
        assertThatThrownBy(() -> FileChoice.parse("1-2000000000", 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 1023, 1024, 1536, 1_048_576, 5_368_709_120L})
    void sizesAreForPeople(long bytes) {
        assertThat(FileChoice.size(bytes)).isNotBlank();
    }

    @Test
    void sizesUseOneDecimalAndTheRightUnit() {
        assertThat(FileChoice.size(0)).isEqualTo("0 B");
        assertThat(FileChoice.size(1023)).isEqualTo("1023 B");
        assertThat(FileChoice.size(1536)).isEqualTo("1.5 KB");
        assertThat(FileChoice.size(1_048_576)).isEqualTo("1.0 MB");
        assertThat(FileChoice.size(5_368_709_120L)).isEqualTo("5.0 GB");
    }

    @Test
    void theListIsNumberedFromOneWithSizes() {
        assertThat(FileChoice.describe(List.of("a/x.bin", "b.txt"), List.of(1536L, 10L)))
                .containsExactly("  1) a/x.bin  (1.5 KB)", "  2) b.txt  (10 B)");
    }
}
