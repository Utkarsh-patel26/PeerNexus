package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DiskCacheTest {

    @Test
    void evictsAsManyOfTheLeastRecentlyReadPiecesAsNeeded() {
        var cache = new DiskCache(1);
        byte[] quarterMiB = new byte[256 * 1024];
        for (int i = 0; i < 4; i++) {
            cache.put(i, quarterMiB);
        }
        assertThat(cache.get(0)).isEqualTo(quarterMiB);
        byte[] halfMiB = new byte[512 * 1024];
        cache.put(4, halfMiB);

        assertThat(cache.get(1)).isNull();
        assertThat(cache.get(2)).isNull();
        assertThat(cache.get(3)).isEqualTo(quarterMiB);
        assertThat(cache.get(0)).isEqualTo(quarterMiB);
        assertThat(cache.get(4)).isEqualTo(halfMiB);
    }

    @Test
    void oversizeReplacementInvalidatesThatEntryAndKeepsOtherEntries() {
        var cache = new DiskCache(1);
        cache.put(0, new byte[] {1});
        cache.put(1, new byte[] {2});
        cache.put(0, new byte[1024 * 1024 + 1]);

        assertThat(cache.get(0)).isNull();
        byte[] result = cache.get(1);
        assertThat(result).containsExactly((byte) 2);
        result[0] = 0;
        assertThat(cache.get(1)).containsExactly((byte) 2);
    }
}
