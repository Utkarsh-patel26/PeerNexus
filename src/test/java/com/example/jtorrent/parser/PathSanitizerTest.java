package com.example.jtorrent.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.PathSanitizer.TargetOs;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** What names a torrent may put on disk, per target system. */
class PathSanitizerTest {

    private static String one(String name, TargetOs os) {
        return PathSanitizer.path(List.of(name), os).get(0);
    }

    @ParameterizedTest
    @CsvSource({"CON,_CON", "con.txt,_con.txt", "Prn,_Prn", "AUX.tar.gz,_AUX.tar.gz", "NUL,_NUL", "COM1,_COM1",
        "com9.log,_com9.log", "LPT1,_LPT1", "lpt9,_lpt9", "COM0,COM0", "CONSOLE,CONSOLE", "COM10,COM10",
        "ACON,ACON", "COM\u00b9,_COM\u00b9", "LPT\u00b2.txt,_LPT\u00b2.txt", "COM\u00b3.log,_COM\u00b3.log"})
    void windowsDeviceNamesAreRenamedWithAndWithoutAnExtension(String name, String expected) {
        assertThat(one(name, TargetOs.WINDOWS)).isEqualTo(expected);
    }

    @Test
    void windowsReplacesTheCharactersItRefusesAndControlCharacters() {
        assertThat(one("a<b>c:d\"e|f?g*h", TargetOs.WINDOWS)).isEqualTo("a_b_c_d_e_f_g_h");
        assertThat(one("a\u0001b\u001fc", TargetOs.WINDOWS)).isEqualTo("a_b_c");
        assertThat(one("back\\slash", TargetOs.WINDOWS)).isEqualTo("back_slash");
    }

    @Test
    void windowsStripsTrailingDotsAndSpaces() {
        assertThat(one("file. ", TargetOs.WINDOWS)).isEqualTo("file");
        assertThat(one("trailing...", TargetOs.WINDOWS)).isEqualTo("trailing");
        assertThat(one("   ", TargetOs.WINDOWS)).as("nothing left of it").isEqualTo("_");
        assertThat(one("keep.dots.inside", TargetOs.WINDOWS)).isEqualTo("keep.dots.inside");
    }

    @ParameterizedTest
    @EnumSource(TargetOs.class)
    void dotsEmptyNamesSmuggledSeparatorsAndNulAreRefusedOnEverySystem(TargetOs os) {
        for (String bad : List.of("..", ".", "", "a/b", "/etc", "x\u0000y")) {
            assertThatThrownBy(() -> PathSanitizer.path(List.of("dir", bad), os)).as("[" + bad + "] on " + os)
                    .isInstanceOf(UnsafePathException.class);
        }
    }

    @ParameterizedTest
    @EnumSource(TargetOs.class)
    void aDriveLetterOrUncStartIsRefusedOnEverySystem(TargetOs os) {
        for (String bad : List.of("C:", "c:foo", "Z:\\x", "\\\\server")) {
            assertThatThrownBy(() -> PathSanitizer.path(List.of(bad, "file"), os)).as(bad)
                    .isInstanceOf(UnsafePathException.class);
        }
    }

    @Test
    void aColonLaterInThePathIsOnlyACharacterToReplaceOnWindows() {
        assertThat(PathSanitizer.path(List.of("dir", "C:x"), TargetOs.WINDOWS)).containsExactly("dir", "C_x");
        assertThat(PathSanitizer.path(List.of("dir", "a:b"), TargetOs.LINUX)).containsExactly("dir", "a:b");
    }

    @Test
    void linuxKeepsEverythingThatIsLegalThere() {
        assertThat(one("a<b>:c|d?e*f\"g", TargetOs.LINUX)).isEqualTo("a<b>:c|d?e*f\"g");
        assertThat(one("CON", TargetOs.LINUX)).isEqualTo("CON");
        assertThat(one("file. ", TargetOs.LINUX)).isEqualTo("file. ");
        assertThat(one("back\\slash", TargetOs.LINUX)).isEqualTo("back\\slash");
    }

    @Test
    void controlCharactersAreReplacedOnEverySystem() {
        for (TargetOs os : TargetOs.values()) {
            assertThat(one("a\nb\tc\u007f", os)).as(os.name()).isEqualTo("a_b_c_");
        }
    }

    @Test
    void unicodeIsComposedWhereTheSystemTreatsNamesAsText() {
        String decomposed = "cafe\u0301";
        String composed = "caf\u00e9";

        assertThat(one(decomposed, TargetOs.WINDOWS)).isEqualTo(composed);
        assertThat(one(decomposed, TargetOs.MACOS)).isEqualTo(composed);
        assertThat(one(decomposed, TargetOs.LINUX)).as("names are bytes on Linux: a file made as sent must be found")
                .isEqualTo(decomposed);
    }

    @Test
    void aLongNameIsCutKeepingItsExtensionAndStaysDistinctFromOtherLongNames() {
        String a = "a".repeat(300) + ".mkv";
        String b = "a".repeat(299) + "b.mkv";

        String cutA = one(a, TargetOs.LINUX);
        String cutB = one(b, TargetOs.LINUX);

        assertThat(cutA.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(255);
        assertThat(cutA).endsWith(".mkv").contains("~");
        assertThat(cutA).isEqualTo(one(a, TargetOs.LINUX));
        assertThat(cutA).isNotEqualTo(cutB);
    }

    @Test
    void aMultiByteNameIsCutOnACharacterBoundary() {
        String name = "\u65e5".repeat(200) + ".txt"; // 3 bytes each

        String cut = one(name, TargetOs.LINUX);

        assertThat(cut.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(255);
        assertThat(cut).doesNotContain("\ufffd").endsWith(".txt");
    }

    @Test
    void aVeryLongPathIsShortenedToFitWindows() {
        List<String> deep = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            deep.add("folder" + i + "_" + "x".repeat(100));
        }
        deep.add("file.bin");

        List<String> safe = PathSanitizer.path(deep, TargetOs.WINDOWS);

        assertThat(String.join("/", safe).length()).isLessThanOrEqualTo(240);
        assertThat(safe).hasSameSizeAs(deep);
        assertThat(safe.get(safe.size() - 1)).endsWith("file.bin".substring(4)).isNotEmpty();
    }

    @Test
    void twoFilesThatBecomeTheSameNameStayTwoFilesAndTheChangeIsRecorded() {
        PathSanitizer.Result result = PathSanitizer.all(
                List.of(List.of("dir", "a:b"), List.of("dir", "a_b"), List.of("dir", "ok.txt")), TargetOs.WINDOWS);

        assertThat(result.paths()).hasSize(3).doesNotHaveDuplicates();
        assertThat(result.paths().get(1)).as("the file that was already fine keeps its name")
                .containsExactly("dir", "a_b");
        assertThat(result.paths().get(0).get(1)).startsWith("a_b").contains("~");
        assertThat(result.changed()).containsOnlyKeys("dir/a:b");
        assertThat(result.changed().get("dir/a:b")).isEqualTo(String.join("/", result.paths().get(0)));
    }

    @Test
    void namesThatDifferOnlyInCaseCollideOnWindowsAndMacButNotOnLinux() {
        List<List<String>> files = List.of(List.of("README"), List.of("readme"));

        assertThat(PathSanitizer.all(files, TargetOs.LINUX).paths()).isEqualTo(files);
        for (TargetOs os : List.of(TargetOs.WINDOWS, TargetOs.MACOS)) {
            List<List<String>> safe = PathSanitizer.all(files, os).paths();
            assertThat(safe.get(0).get(0).toLowerCase()).as(os.name()).isNotEqualTo(safe.get(1).get(0).toLowerCase());
        }
    }

    @Test
    void aCollisionAtThePathLimitKeepsItsExtensionAndFitsTheBudget() {
        List<String> first = List.of("folder", "a".repeat(229) + ".txt");
        List<String> second = List.of("folder", "A".repeat(229) + ".txt");

        List<List<String>> paths = PathSanitizer.all(List.of(first, second), TargetOs.WINDOWS).paths();

        assertThat(paths.getFirst()).isEqualTo(first);
        assertThat(String.join("/", paths.getLast())).hasSize(240).contains("~").endsWith(".txt");
    }

    @Test
    void repeatedNamesKeepTheirDeterministicOrderAcrossAnImport() {
        List<String> original = List.of("folder", "sample.bin");
        List<List<String>> files = java.util.Collections.nCopies(256, original);

        var staged = PathSanitizer.all(files, TargetOs.WINDOWS);
        var prefix = PathSanitizer.all(files.subList(0, 2), TargetOs.WINDOWS);

        assertThat(staged.paths()).hasSize(files.size()).doesNotHaveDuplicates();
        assertThat(staged.paths().subList(0, 2)).isEqualTo(prefix.paths());
        assertThat(staged.renamedForCollision()).hasSize(files.size() - 1).doesNotContain(0);
    }

    @ParameterizedTest
    @EnumSource(TargetOs.class)
    void whateverIsAcceptedStaysInsideTheDownloadFolder(TargetOs os) {
        List<String> hostile = List.of("..\\..\\evil", "....//x", "%2e%2e", "a/../../b", "~root", "..%00", "...", ".. ",
                " ..", "x\u202e", "\u2025", "con", "..\\");
        for (String name : hostile) {
            try {
                List<String> safe = PathSanitizer.path(List.of("sub", name, "f"), os);

                // the separators the system itself would act on: both kinds on Windows, only / elsewhere
                String separators = os == TargetOs.WINDOWS ? "[/\\\\]" : "/";
                for (String part : String.join("/", safe).split(separators, -1)) {
                    assertThat(part).as(os + " [" + name + "] -> " + safe).isNotEmpty().isNotIn(".", "..");
                }
                assertThat(String.join("/", safe)).doesNotStartWith("/");
            } catch (UnsafePathException refused) {
                // refusing is as safe as it gets
                assertThat(refused.getMessage()).isNotBlank();
            }
        }
    }

    @Test
    void theSuffixOfARenamedFileIsTheStartOfASha256OfItsOriginalPath() throws Exception {
        PathSanitizer.Result result = PathSanitizer.all(
                List.of(List.of("dir", "a:b"), List.of("dir", "a_b")), TargetOs.WINDOWS);

        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest("dir/a:b#0".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String expected = String.format("%02x%02x%02x%02x", digest[0], digest[1], digest[2], digest[3]);
        assertThat(result.paths().get(0).get(1)).isEqualTo("a_b~" + expected);
    }
}
