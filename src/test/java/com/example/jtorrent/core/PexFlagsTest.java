package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PexFlagsTest {

    @Test
    void anEncryptedPeerIsAdvertisedAsOneThatPrefersEncryption() {
        assertThat(TorrentSession.pexFlags(false, true, false)).isEqualTo(0x11);
        assertThat(TorrentSession.pexFlags(false, false, false)).isEqualTo(0x10);
    }

    @Test
    void seedAndHolepunchBitsAreKept() {
        assertThat(TorrentSession.pexFlags(true, false, false)).isEqualTo(0x12);
        assertThat(TorrentSession.pexFlags(true, true, true)).isEqualTo(0x1f);
    }
}
