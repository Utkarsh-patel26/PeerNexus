package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.net.PathKind;
import com.example.jtorrent.net.PunchedSockets;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class PunchedInboundPathTest {

    private static PathKind kindOfAccepted(boolean fromAPunch) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
                Socket accepted = server.accept()) {
            if (fromAPunch) {
                PunchedSockets.mark(accepted);
            }
            PeerConnection connection = new PeerConnection(new byte[20], new byte[20]);
            connection.accept(accepted, 5_000);
            return connection.pathKind();
        }
    }

    @Test
    void anIncomingConnectionThatCameFromAHolePunchIsShownAsPunched() throws Exception {
        assertThat(kindOfAccepted(true)).isEqualTo(PathKind.PUNCHED);
    }

    @Test
    void aConnectionHandedOverFromAPunchIsMarkedBeforeItIsServed() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
                Socket accepted = server.accept()) {
            boolean[] markedWhenServed = {false};

            PunchedSockets.handOver(accepted, socket -> markedWhenServed[0] = PunchedSockets.isMarked(socket));

            assertThat(markedWhenServed[0]).isTrue();
        }
    }

    @Test
    void anOrdinaryIncomingConnectionIsNotShownAsPunched() throws Exception {
        assertThat(kindOfAccepted(false)).isEqualTo(PathKind.LAN);
    }
}
