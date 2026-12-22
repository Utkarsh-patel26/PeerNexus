package com.example.jtorrent.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.persistence.DownloadList.Entry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DownloadListTest {

    @TempDir
    Path tempDir;

    private Path file() {
        return tempDir.resolve("state").resolve("downloads.json");
    }

    @Test
    void whatWasAddedIsThereAfterARestartInTheOrderItWasAdded() {
        DownloadList list = new DownloadList(file());
        list.put("b".repeat(40), new Entry("link", "peernexus://s/x?n=y", "C:\\Users\\me\\Downloads"));
        list.put("a".repeat(40), new Entry("file", "/tmp/a.torrent", "/data"));

        var loaded = new DownloadList(file()).load();

        assertThat(loaded.keySet()).containsExactly("b".repeat(40), "a".repeat(40));
        assertThat(loaded.get("b".repeat(40))).isEqualTo(
                new Entry("link", "peernexus://s/x?n=y", "C:\\Users\\me\\Downloads"));
    }

    @Test
    void aRemovedDownloadIsGone() {
        DownloadList list = new DownloadList(file());
        list.put("a".repeat(40), new Entry("magnet", "magnet:?xt=urn:btih:" + "a".repeat(40), "/d"));
        list.put("b".repeat(40), new Entry("magnet", "magnet:?xt=urn:btih:" + "b".repeat(40), "/d"));

        list.remove("a".repeat(40));

        assertThat(new DownloadList(file()).load().keySet()).containsExactly("b".repeat(40));
    }

    @Test
    void addingTheSameDownloadAgainReplacesItInsteadOfDoubling() {
        DownloadList list = new DownloadList(file());
        list.put("a".repeat(40), new Entry("file", "/one.torrent", "/d1"));
        list.put("a".repeat(40), new Entry("file", "/one.torrent", "/d2"));

        assertThat(new DownloadList(file()).load()).hasSize(1);
        assertThat(new DownloadList(file()).load().get("a".repeat(40)).outputDir()).isEqualTo("/d2");
    }

    @Test
    void batchPauseSurvivesSourceRegistrationAndIndividualResume() {
        DownloadList list = new DownloadList(file());
        String first = "a".repeat(40);
        String second = "b".repeat(40);
        Entry source = new Entry("link", "fixture", "/d");
        list.put(first, source);
        list.put(second, new Entry("file", "/fixture.torrent", "/d"));
        list.setPaused(java.util.List.of(first, second), true);
        list.put(first, source);
        list.setPaused(java.util.List.of(second), false);
        var entries = new DownloadList(file()).load();
        assertThat(entries.get(first).paused()).isTrue();
        assertThat(entries.get(second).paused()).isFalse();
        assertThat(entries.keySet()).containsExactly(first, second);
    }

    @Test
    void aMissingFileIsAnEmptyList() {
        assertThat(new DownloadList(file()).load()).isEmpty();
    }

    @Test
    void aDamagedFileIsAnEmptyListNotAnErrorAndTheNextAddRepairsIt() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{ this is not json", StandardCharsets.UTF_8);
        DownloadList list = new DownloadList(file());

        assertThat(list.load()).isEmpty();

        list.put("a".repeat(40), new Entry("file", "/a.torrent", "/d"));
        assertThat(new DownloadList(file()).load()).hasSize(1);
    }

    @Test
    void entriesWithTheWrongShapeAreSkippedAndTheGoodOnesKept() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"downloads\": {\"" + "a".repeat(40) + "\": {\"kind\": \"file\", \"input\": "
                + "\"/a.torrent\", \"outputDir\": \"/d\"}, \"nothex\": {\"kind\": \"file\", \"input\": \"x\", "
                + "\"outputDir\": \"y\"}, \"" + "b".repeat(40) + "\": {\"kind\": 5}, \"" + "c".repeat(40)
                + "\": \"text\", \"" + "d".repeat(40) + "\": {\"kind\": \"weird\", \"input\": \"x\", \"outputDir\": "
                + "\"y\"}}}", StandardCharsets.UTF_8);

        assertThat(new DownloadList(file()).load().keySet()).containsExactly("a".repeat(40));
    }

    @Test
    void theFileIsWrittenWholeSoACrashNeverLeavesHalfOfIt() throws Exception {
        DownloadList list = new DownloadList(file());
        list.put("a".repeat(40), new Entry("file", "/a.torrent", "/d"));

        try (var names = Files.list(file().getParent())) {
            assertThat(names.map(p -> p.getFileName().toString()).toList()).containsExactly("downloads.json");
        }
    }
}
