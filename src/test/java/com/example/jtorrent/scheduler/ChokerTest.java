package com.example.jtorrent.scheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Choker Tests")
class ChokerTest {

    @Test
    @DisplayName("Create choker with upload slots")
    void testCreateChoker() {
        Choker choker = new Choker(4);
        assertNotNull(choker);
    }

    @Test
    @DisplayName("Get upload slots")
    void testGetUploadSlots() {
        Choker choker = new Choker(5);
        assertEquals(5, choker.getUploadSlots());
    }

    @Test
    @DisplayName("Choker with different slot counts")
    void testChokerWithDifferentSlots() {
        Choker choker1 = new Choker(2);
        Choker choker2 = new Choker(8);

        assertEquals(2, choker1.getUploadSlots());
        assertEquals(8, choker2.getUploadSlots());
    }
}
