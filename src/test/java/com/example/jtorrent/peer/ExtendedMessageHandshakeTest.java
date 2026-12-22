package com.example.jtorrent.peer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ExtendedMessageHandshakeTest {
  @Test
  void acceptsUnsortedPeerKeysWithoutRelaxingTorrentParsing() throws Exception {
    byte[] data = "d4:ipv44:abcd12:complete_agoi5e1:md11:ut_metadatai1e1:ai2eee"
        .getBytes(StandardCharsets.US_ASCII);
    assertTrue(new ExtendedMessage(0, data).parseHandshake().containsKey("m"));
    assertThrows(BencodeException.class, () -> new BencodeParser(data).parse());
  }

  @Test
  void rejectsRepeatedKeysAndTrailingBytes() {
    for (String data : new String[] {"d1:mi1e1:ai2e1:mi3ee", "d1:mdeeX"}) {
      ExtendedMessage message = new ExtendedMessage(0, data.getBytes(StandardCharsets.US_ASCII));
      assertThrows(BencodeException.class, message::parseHandshake);
    }
  }
}
