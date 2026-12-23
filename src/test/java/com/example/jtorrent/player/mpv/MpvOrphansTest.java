package com.example.jtorrent.player.mpv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stand-in player is another Java process that waits for input which never comes. */
class MpvOrphansTest {

    @TempDir
    Path notes;

    private String before;
    private Process player;

    /** Waits until its input ends. */
    public static final class Waits {
        public static void main(String[] args) throws Exception {
            System.in.read();
        }
    }

    @BeforeEach
    void start() throws Exception {
        before = System.setProperty(MpvOrphans.DIRECTORY, notes.toString());
        player = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), Waits.class.getName()).start();
    }

    @AfterEach
    void stop() throws Exception {
        if (before == null) {
            System.clearProperty(MpvOrphans.DIRECTORY);
        } else {
            System.setProperty(MpvOrphans.DIRECTORY, before);
        }
        player.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
    }

    private Path note() {
        return notes.resolve(player.pid() + ".player");
    }

    @Test
    void thePlayerOfALivingEngineIsLeftAloneAndItsNoteGoesWithIt() throws Exception {
        MpvOrphans.remember(player.toHandle());

        assertThat(MpvOrphans.close(process -> true)).isZero();
        assertThat(player.isAlive()).isTrue();

        player.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(5)).until(() -> Files.notExists(note()));
    }

    @Test
    void thePlayerOfAKilledEngineIsClosed() throws Exception {
        // the number of this test's own process with another start time: the engine that had it is gone
        Files.writeString(note(), MpvOrphans.describe(player.toHandle()) + "\n" + ProcessHandle.current().pid() + " 1");

        assertThat(MpvOrphans.close(process -> true)).isEqualTo(1);

        assertThat(player.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(note()).doesNotExist();
    }

    @Test
    void anotherProgramThatGotTheNumberOfAPlayerIsNeverEnded() throws Exception {
        String gone = "\n" + ProcessHandle.current().pid() + " 1";
        Files.writeString(note(), player.pid() + " 12345" + gone);
        assertThat(MpvOrphans.close(process -> true)).as("another start time").isZero();

        Files.writeString(note(), MpvOrphans.describe(player.toHandle()) + gone);
        assertThat(MpvOrphans.close()).as("java is not mpv").isZero();

        assertThat(player.isAlive()).isTrue();
        assertThat(note()).doesNotExist();
    }

    @Test
    void aDamagedNoteIsRemovedWithoutTouchingAnything() throws Exception {
        Files.writeString(note(), "nonsense");

        assertThat(MpvOrphans.close(process -> true)).isZero();
        assertThat(player.isAlive()).isTrue();
        assertThat(note()).doesNotExist();
    }
}
