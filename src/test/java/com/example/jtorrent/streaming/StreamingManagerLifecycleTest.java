package com.example.jtorrent.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.example.jtorrent.core.TorrentSession;
import org.junit.jupiter.api.Test;

class StreamingManagerLifecycleTest {

    @Test
    void theServerListensOnARealPortOnlyWhileStarted() throws Exception {
        StreamingManager manager = new StreamingManager(0);
        assertThat(manager.getPort()).isEqualTo(-1);

        manager.start();
        assertThat(manager.getPort()).isPositive();

        manager.stop();
        assertThat(manager.getPort()).isEqualTo(-1);
    }

    @Test
    void streamingASessionWithoutMetadataIsRefused() {
        StreamingManager manager = new StreamingManager(0);

        assertThatThrownBy(() -> manager.startStreaming(mock(TorrentSession.class), 0))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("metadata");
    }

    @Test
    void readingAnUnknownStreamFails() {
        StreamingManager manager = new StreamingManager(0);

        assertThatThrownBy(() -> manager.readData("nope", 0, 0, 1)).isInstanceOf(IllegalStateException.class);
        assertThat(manager.getSession("nope", 0)).isNull();
    }
}
