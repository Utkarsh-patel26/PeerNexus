package com.example.jtorrent.core;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import java.io.IOException;
import java.util.List;

/** Connections that send nothing and pass each message of a group to {@code send}, where the tests look at them. */
final class FakePeers {

    private FakePeers() {
    }

    static PeerConnection connection() {
        PeerConnection connection = mock(PeerConnection.class);
        try {
            doAnswer(call -> {
                for (Message message : call.<List<Message>>getArgument(0)) {
                    connection.send(message);
                }
                return null;
            }).when(connection).sendAll(anyList());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        return connection;
    }
}
