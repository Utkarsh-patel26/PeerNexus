package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.player.PlayerFactory;
import com.example.jtorrent.player.PlayerService;
import com.example.jtorrent.support.ScriptedBackend;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PlayerControllerTest {

  @TempDir
  Path tempDir;

  private final ScriptedBackend backend = new ScriptedBackend();
  private final PlayerService service = new PlayerService(() -> null, hash -> null,
      (name, window) -> new PlayerFactory.Created(backend, ""));
  private final PlayerController controller = new PlayerController(service);

  private static int status(Runnable call) {
    try {
      call.run();
    } catch (HttpStatusException e) {
      return e.status();
    }
    return 200;
  }

  @Test
  void theStateOfAnIdlePlayerIsIdle() {
    Map<String, Object> data = JsonResponse.parse(controller.state());

    assertThat(data.toString()).contains("idle");
  }

  @Test
  void playNeedsAHashAndAFileNumberThatIsNotNegative() {
    assertThat(status(() -> controller.play("{\"hash\":\"ab\",\"file\":1.5}"))).isEqualTo(400);
    assertThat(status(() -> controller.play("{\"hash\":\"ab\",\"file\":4294967296}"))).isEqualTo(400);
    assertThat(status(() -> controller.play("{}"))).isEqualTo(400);
    assertThat(status(() -> controller.play("{\"hash\":\"\"}"))).isEqualTo(400);
    assertThat(status(() -> controller.play("{\"hash\":\"ab\",\"file\":-1}"))).isEqualTo(400);
    assertThat(status(() -> controller.play("{\"hash\":\"ab\",\"file\":\"x\"}"))).isEqualTo(400);
  }

  @Test
  void playAnswersAtOnceAndTheStateTellsWhyAnUnknownDownloadCouldNotPlay() {
    String answer = controller.play("{\"hash\":\"" + "ab".repeat(20) + "\",\"file\":1}");

    assertThat(answer).contains("loading").contains("\"fileIndex\":1");
    await().atMost(Duration.ofSeconds(10)).until(() -> controller.state().contains("No download with this hash"));
  }

  @Test
  void commandsWithNothingPlayingAreRefusedWith409() {
    assertThat(status(controller::pause)).isEqualTo(409);
    assertThat(status(controller::resume)).isEqualTo(409);
    assertThat(status(() -> controller.seek("{\"positionMs\":10}"))).isEqualTo(409);
    assertThat(status(() -> controller.speed("{\"speed\":2}"))).isEqualTo(409);
    assertThat(status(() -> controller.volume("{\"percent\":50}"))).isEqualTo(409);
    assertThat(status(() -> controller.audio("{\"id\":1}"))).isEqualTo(409);
    assertThat(status(() -> controller.subtitle("{\"id\":-1}"))).isEqualTo(409);
  }

  @Test
  void commandsNeedTheirValues() {
    assertThat(status(() -> controller.seek("{}"))).isEqualTo(400);
    assertThat(status(() -> controller.seek("{\"positionMs\":-1}"))).isEqualTo(400);
    assertThat(status(() -> controller.speed("{}"))).isEqualTo(400);
    assertThat(status(() -> controller.volume("{}"))).isEqualTo(400);
    assertThat(status(() -> controller.audio("{}"))).isEqualTo(400);
    assertThat(status(() -> controller.subtitle("{}"))).isEqualTo(400);
  }

  @Test
  void commandsReachThePlayerWhilePlayingAndTheAnswerIsTheNewState() throws Exception {
    Path file = tempDir.resolve("a.mkv");
    Files.write(file, new byte[10]);
    service.playFile(file, 0);

    String seeked = controller.seek("{\"positionMs\":5000,\"play\":true}");
    controller.seek("{\"positionMs\":7000}");
    controller.speed("{\"speed\":1.5}");
    controller.volume("{\"percent\":40}");
    controller.audio("{\"id\":2}");
    controller.subtitle("{\"id\":3}");
    controller.pause();
    controller.resume();

    assertThat(seeked).contains("\"state\":\"playing\"");
    assertThat(backend.calls).contains("seekAndPlay 5000", "seek 7000", "speed 1.5", "volume 40", "audio 2",
        "subtitle 3", "pause");
    assertThat(controller.stop()).contains("idle");
    assertThat(backend.calls).contains("close");
  }
}
