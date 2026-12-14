package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.gui.presenter.PlayerViewPresenter.KeyAction;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlayerViewPresenterTest {

  @Test
  void aTimeShowsMinutesAndSecondsAndHoursFromAnHourOn() {
    assertThat(PlayerViewPresenter.time(0)).isEqualTo("0:00");
    assertThat(PlayerViewPresenter.time(65_900)).isEqualTo("1:05");
    assertThat(PlayerViewPresenter.time(3_600_000)).isEqualTo("1:00:00");
    assertThat(PlayerViewPresenter.time(-5)).isEqualTo("0:00");
  }

  @Test
  void keysMapToTheirActions() {
    assertThat(PlayerViewPresenter.keyAction("SPACE", false)).isEqualTo(KeyAction.TOGGLE_PAUSE);
    assertThat(PlayerViewPresenter.keyAction("LEFT", false)).isEqualTo(KeyAction.SEEK_BACK);
    assertThat(PlayerViewPresenter.keyAction("LEFT", true)).isEqualTo(KeyAction.SEEK_BACK_LONG);
    assertThat(PlayerViewPresenter.keyAction("RIGHT", true)).isEqualTo(KeyAction.SEEK_FORWARD_LONG);
    assertThat(PlayerViewPresenter.keyAction("F", false)).isEqualTo(KeyAction.FULLSCREEN);
    assertThat(PlayerViewPresenter.keyAction("ESCAPE", false)).isEqualTo(KeyAction.EXIT_FULLSCREEN);
    assertThat(PlayerViewPresenter.keyAction("M", false)).isEqualTo(KeyAction.MUTE);
    assertThat(PlayerViewPresenter.keyAction("Q", false)).isEqualTo(KeyAction.NONE);
  }

  @Test
  void seekStepsAreFiveAndThirtySecondsAndOtherActionsDoNotSeek() {
    assertThat(PlayerViewPresenter.seekStep(KeyAction.SEEK_BACK)).isEqualTo(-5_000);
    assertThat(PlayerViewPresenter.seekStep(KeyAction.SEEK_FORWARD)).isEqualTo(5_000);
    assertThat(PlayerViewPresenter.seekStep(KeyAction.SEEK_BACK_LONG)).isEqualTo(-30_000);
    assertThat(PlayerViewPresenter.seekStep(KeyAction.SEEK_FORWARD_LONG)).isEqualTo(30_000);
    assertThat(PlayerViewPresenter.seekStep(KeyAction.MUTE)).isZero();
  }

  @Test
  void aSeekTargetStaysInsideTheFile() {
    assertThat(PlayerViewPresenter.seekTarget(2_000, -5_000, 60_000)).isZero();
    assertThat(PlayerViewPresenter.seekTarget(58_000, 30_000, 60_000)).isEqualTo(59_999);
    assertThat(PlayerViewPresenter.seekTarget(10_000, 5_000, 0)).isEqualTo(15_000);
  }

  @Test
  void theSpeedKeysStepThroughTheMenuAndStopAtItsEnds() {
    assertThat(PlayerViewPresenter.nextSpeed(1.0, true)).isEqualTo(1.25);
    assertThat(PlayerViewPresenter.nextSpeed(1.0, false)).isEqualTo(0.75);
    assertThat(PlayerViewPresenter.nextSpeed(3.0, true)).isEqualTo(3.0);
    assertThat(PlayerViewPresenter.nextSpeed(0.5, false)).isEqualTo(0.5);
    assertThat(PlayerViewPresenter.nextSpeed(1.1, true)).isEqualTo(1.25);
  }

  @Test
  void theStatusLineSaysWhatThePlayerWaitsForOrShowsTheError() {
    assertThat(PlayerViewPresenter.statusLine(Map.of("state", "loading")))
        .startsWith("Loading");
    assertThat(PlayerViewPresenter.statusLine(Map.of("state", "playing", "buffering", true, "bufferPercent", 40)))
        .isEqualTo("Buffering 40%");
    assertThat(PlayerViewPresenter.statusLine(Map.of("state", "playing", "buffering", false))).isEmpty();
    assertThat(PlayerViewPresenter.statusLine(Map.of("state", "failed", "error", "no mpv"))).isEqualTo("no mpv");
  }

  @Test
  void downloadedRangesAreClampedAndEmptyOnesDropped() {
    List<double[]> ranges = PlayerViewPresenter.downloadedRanges(
        Map.of("downloaded", List.of(List.of(0.0, 0.25), List.of(0.5, 1.5), List.of(0.7, 0.7))));

    assertThat(ranges).hasSize(2);
    assertThat(ranges.get(0)).containsExactly(0.0, 0.25);
    assertThat(ranges.get(1)).containsExactly(0.5, 1.0);
    assertThat(PlayerViewPresenter.downloadedRanges(Map.of())).isEmpty();
  }

  @Test
  void theThumbIsAtThePositionOverTheDurationAndAtTheStartWhenTheDurationIsUnknown() {
    assertThat(PlayerViewPresenter.fraction(Map.of("positionMs", 30_000L, "durationMs", 120_000L))).isEqualTo(0.25);
    assertThat(PlayerViewPresenter.fraction(Map.of("positionMs", 30_000L, "durationMs", 0L))).isZero();
    assertThat(PlayerViewPresenter.fraction(Map.of("positionMs", 900_000L, "durationMs", 120_000L))).isEqualTo(1.0);
  }
}
