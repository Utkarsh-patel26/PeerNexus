package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.Mp4Builder;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class Mp4LayoutTest {

    private static Mp4Layout inspect(byte[] file, List<long[]> reads) throws Exception {
        return Mp4Layout.inspect((offset, length) -> {
            reads.add(new long[] {offset, length});
            int from = (int) Math.min(offset, file.length);
            return Arrays.copyOfRange(file, from, (int) Math.min(file.length, offset + length));
        }, file.length);
    }

    @Test
    void anIndexAfterTheMediaDataIsFoundByReadingOnlyBoxHeaders() throws Exception {
        byte[] file = Mp4Builder.indexAtEnd(3_000_000, 40_000);
        List<long[]> reads = new ArrayList<>();

        Mp4Layout layout = inspect(file, reads);

        assertThat(layout.mp4()).isTrue();
        assertThat(layout.moovAfterMedia()).isTrue();
        assertThat(layout.moovLength()).isEqualTo(40_008);
        assertThat(layout.moovOffset()).isEqualTo(file.length - 40_008);
        assertThat(reads).as("three headers, not the media data").hasSize(3);
        assertThat(reads).allMatch(read -> read[1] <= 16);
    }

    @Test
    void anIndexBeforeTheMediaDataIsNotAtTheEnd() throws Exception {
        byte[] file = Mp4Builder.indexFirst(3_000_000, 40_000);
        List<long[]> reads = new ArrayList<>();

        Mp4Layout layout = inspect(file, reads);

        assertThat(layout.moovAfterMedia()).isFalse();
        assertThat(layout.moovOffset()).isEqualTo(28);
        assertThat(reads).as("it stops at the index").hasSize(2);
    }

    @Test
    void aBoxThatStatesItsSizeIn64BitsAndAFreeBoxAreWalkedOver() throws Exception {
        byte[] file = Mp4Builder.indexAtEndWithLargeSizeBox(2_000_000, 10_000);

        Mp4Layout layout = inspect(file, new ArrayList<>());

        assertThat(layout.moovAfterMedia()).isTrue();
        assertThat(layout.moovOffset()).isEqualTo(file.length - 10_008);
    }

    @Test
    void aFileThatIsNotAnMp4IsSaidNotToBe() throws Exception {
        byte[] file = new byte[10_000];
        Arrays.fill(file, (byte) 0x1A); // the start of a Matroska file is not a box

        assertThat(inspect(file, new ArrayList<>()).mp4()).isFalse();
        assertThat(inspect(new byte[4], new ArrayList<>()).mp4()).as("too short to hold a box").isFalse();
    }

    @Test
    void aBrokenBoxSizeStopsTheWalkWithoutLooping() throws Exception {
        byte[] file = Mp4Builder.indexAtEnd(1000, 100);
        file[28] = 0; // the mdat box follows the 28 bytes of ftyp; size 4 is smaller than a header
        file[29] = 0;
        file[30] = 0;
        file[31] = 4;

        Mp4Layout layout = inspect(file, new ArrayList<>());

        assertThat(layout.moovOffset()).isEqualTo(-1);
        assertThat(layout.mp4()).isTrue();
    }
}
