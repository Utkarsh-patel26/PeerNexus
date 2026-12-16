package com.example.jtorrent.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The system's "open this link" event is asked for on macOS only: elsewhere the window toolkit must not even be named. */
class MacOpenUriTest {

  private static MacOpenUri.Classes recording(List<String> asked) {
    return name -> {
      asked.add(name);
      throw new ClassNotFoundException(name);
    };
  }

  @Test
  void linuxAndWindowsNeverLoadTheWindowToolkit() {
    List<String> asked = new ArrayList<>();

    boolean linux = MacOpenUri.install(link -> { }, "Linux", recording(asked));
    boolean windows = MacOpenUri.install(link -> { }, "Windows 11", recording(asked));

    assertThat(linux).isFalse();
    assertThat(windows).isFalse();
    assertThat(asked).as("a class of java.awt was looked up, which kills the native executable on Linux").isEmpty();
  }

  @Test
  void macOsAsksForTheDesktopClassAndAnswersFalseWhenItIsMissing() {
    List<String> asked = new ArrayList<>();

    boolean installed = MacOpenUri.install(link -> { }, "Mac OS X", recording(asked));

    assertThat(installed).isFalse();
    assertThat(asked).containsExactly("java.awt.Desktop");
  }
}
