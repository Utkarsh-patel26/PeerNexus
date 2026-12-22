package com.example.jtorrent.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.jtorrent.peer.MetadataMessage;
import com.example.jtorrent.peer.MetadataServer;
import java.nio.ReadOnlyBufferException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MetadataIntegrityTest {
    @Test
    void fileAndLinkKeepExactInfoBytesAndIndependentPieceHashes() throws Exception {
        byte[] hashes = new byte[20 * 1500];
        new java.util.Random(19).nextBytes(hashes);
        var info = Map.of("name", "file", "length", 1499L * 16384 + 13, "piece length", 16384, "pieces", hashes);
        byte[] encoded = BencodeParser.encode(info);
        byte[] file = BencodeParser.encode(Map.of("announce", "http://127.0.0.1", "info", info, "other", "value"));
        TorrentFile fromFile = TorrentFile.parse(file);
        TorrentFile fromLink = TorrentFile.parseInfoDict(encoded.clone(), List.of());
        Arrays.fill(file, (byte) 0);
        for (TorrentFile torrent : List.of(fromFile, fromLink)) {
            assertThat(torrent.infoBytes()).isEqualTo(encoded);
            assertThat(torrent.infoHash()).isEqualTo(MessageDigest.getInstance("SHA-1").digest(encoded));
            assertThat(torrent.pieceCount()).isEqualTo(1500);
            assertThrows(ReadOnlyBufferException.class, () -> torrent.infoView().put((byte) 0));
            assertThrows(IndexOutOfBoundsException.class, () -> torrent.pieces().get(1500));
            byte[] expected = Arrays.copyOfRange(hashes, hashes.length - 20, hashes.length);
            torrent.pieces().get(1499)[0]++;
            ((byte[]) torrent.infoMap().get("pieces"))[hashes.length - 1]++;
            assertThat(torrent.pieceHashes().matches(1499, expected)).isTrue();
            var server = new MetadataServer(torrent);
            for (int i : List.of(1, 0, 1)) {
                var answer = server.answer(MetadataMessage.createRequest(i), 0);
                int start = i * MetadataMessage.PIECE_SIZE;
                assertThat(answer.getData()).isEqualTo(Arrays.copyOfRange(encoded, start,
                        Math.min(encoded.length, start + MetadataMessage.PIECE_SIZE)));
            }
        }
    }

    @Test
    void bothEntryPointsRequireAHashForTheShortFinalPiece() throws Exception {
        var info = Map.of("name", "file", "length", 16385, "piece length", 16384, "pieces", new byte[20]);
        assertThrows(BencodeException.class, () -> TorrentFile.parse(BencodeParser.encode(Map.of("info", info))));
        assertThrows(BencodeException.class, () -> TorrentFile.parseInfoDict(BencodeParser.encode(info), List.of()));
    }
}
