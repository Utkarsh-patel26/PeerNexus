package com.example.jtorrent.room;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.identity.IdentityStore;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

@Timeout(15)
class RoomShutdownTest {
    @Test
    void shutdownOwnsIncompleteAndLateHellos(@TempDir Path state) throws Exception {
        RoomTransport transport = mock(RoomTransport.class);
        var accepted = ArgumentCaptor.forClass(RoomTransport.Acceptor.class);
        var identity = new IdentityStore(state).loadOrCreate();
        RoomTransport.Link first = stalled();
        RoomTransport.Link second = stalled();
        try (Room room = Room.create(identity, "Host", "Test", List.of(URI.create("ws://127.0.0.1:9999")),
                transport, RoomOptions.defaults().maxMembers(2).timeouts(60000, 1000))) {
            verify(transport).listen(any(), accepted.capture());
            accepted.getValue().accepted(first);
            accepted.getValue().accepted(second);
            RoomTransport.Link excess = mock(RoomTransport.Link.class);
            accepted.getValue().accepted(excess);
            verify(excess).close();
        }
        verify(first).close();
        verify(second).close();
        RoomTransport.Link late = mock(RoomTransport.Link.class);
        accepted.getValue().accepted(late);
        verify(late).close();
    }

    private static RoomTransport.Link stalled() {
        RoomTransport.Link link = mock(RoomTransport.Link.class);
        var closed = new java.util.concurrent.CountDownLatch(1);
        when(link.in()).thenReturn(new InputStream() {
            @Override
            public int read() throws java.io.IOException {
                try {
                    closed.await();
                    return -1;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(e);
                }
            }
        });
        org.mockito.Mockito.doAnswer(call -> {
            closed.countDown();
            return null;
        }).when(link).close();
        return link;
    }
}
