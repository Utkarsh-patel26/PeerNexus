package com.example.jtorrent.player.mpv;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MpvLauncherTest {

    private static Optional<Path> find(String configured, Map<String, String> env, String os, Path launcher,
            String path, Set<Path> existing) {
        return MpvLauncher.find(configured, env, os, launcher, path, existing::contains);
    }

    @Test
    void theConfiguredPathComesFirstThenTheEnvironmentThenTheInstalledCopyThenThePath() {
        Path configured = Path.of("C:/tools/mpv.exe");
        Path fromEnvironment = Path.of("D:/env/mpv.exe");
        Path installed = Path.of("C:/Apps/PeerNexus/mpv/mpv.exe");
        Path onPath = Path.of("C:/bin/mpv.exe");
        Path launcher = Path.of("C:/Apps/PeerNexus/PeerNexus.exe");
        Map<String, String> env = Map.of(MpvLauncher.ENVIRONMENT_VARIABLE, "D:/env/mpv.exe");
        Set<Path> all = Set.of(configured, fromEnvironment, installed, onPath);

        assertThat(find("C:/tools/mpv.exe", env, "Windows 11", launcher, "C:/bin", all)).contains(configured);
        assertThat(find("", env, "Windows 11", launcher, "C:/bin", all)).contains(fromEnvironment);
        assertThat(find("", Map.of(), "Windows 11", launcher, "C:/bin", all)).contains(installed);
        assertThat(find("", Map.of(), "Windows 11", null, "C:/bin", all)).contains(onPath);
    }

    @Test
    void aConfiguredPathThatIsNotThereFallsThroughToTheNextPlace() {
        Path onPath = Path.of("/usr/bin/mpv");

        assertThat(find("/nowhere/mpv", Map.of(), "Linux", null, "/usr/local/bin:/usr/bin", Set.of(onPath)))
                .contains(onPath);
    }

    @Test
    void theInstalledCopyIsFoundNextToTheLauncherOnEachSystem() {
        assertThat(find("", Map.of(), "Linux", Path.of("/opt/peernexus/bin/PeerNexus"), "",
                Set.of(Path.of("/opt/peernexus/mpv/mpv")))).isPresent();
        assertThat(find("", Map.of(), "Mac OS X", Path.of("/Applications/PeerNexus.app/Contents/MacOS/PeerNexus"), "",
                Set.of(Path.of("/Applications/PeerNexus.app/Contents/Resources/mpv/mpv")))).isPresent();
    }

    @Test
    void theMacBundleOfMpvInsideTheApplicationIsFound() {
        Path bundled = Path.of("/Applications/PeerNexus.app/Contents/mpv/mpv.app/Contents/MacOS/mpv");

        assertThat(find("", Map.of(), "Mac OS X", Path.of("/Applications/PeerNexus.app/Contents/MacOS/PeerNexus"), "",
                Set.of(bundled))).contains(bundled);
        assertThat(find("", Map.of(), "Linux", Path.of("/Applications/PeerNexus.app/Contents/MacOS/PeerNexus"), "",
                Set.of(bundled))).as("only on macOS").isEmpty();
    }

    @Test
    void whenThereIsNoMpvNothingIsFound() {
        assertThat(find("", Map.of(), "Linux", null, "/usr/bin", Set.of())).isEmpty();
    }

    @Test
    void theCommandLineStartsMpvIdlePausedWithItsControlChannelAndOnlyUsesWidWhenGivenAWindow() {
        List<String> own = MpvLauncher.command(
                new MpvLauncher.Options(Path.of("mpv"), 0, "PeerNexus", true), "/tmp/x.sock");
        List<String> embedded = MpvLauncher.command(
                new MpvLauncher.Options(Path.of("mpv"), 4242, "PeerNexus", false), "/tmp/x.sock");

        assertThat(own).contains("--idle=yes", "--pause=yes", "--keep-open=yes", "--no-terminal",
                "--input-ipc-server=/tmp/x.sock", "--title=PeerNexus");
        assertThat(own).noneMatch(a -> a.startsWith("--wid")).doesNotContain("--osc=no");
        assertThat(embedded).contains("--wid=4242", "--osc=no");
    }
}
