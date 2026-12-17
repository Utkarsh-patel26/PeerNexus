package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.room.CallSignal;
import com.example.jtorrent.room.Room;
import com.example.jtorrent.room.RoomService;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * A room hands every message of an extension type to every feature that listens, so the message types of two features must
 * never be the same number: a call signal that a watch party took for a buffering report (or the other way round) would
 * be a bug that only shows with one particular body.
 */
class PartyTypesTest {

  @Test
  void thePartysTypesAreDistinctAndDoNotMeetTheRoomsOwn() throws IllegalAccessException {
    Set<Integer> seen = new HashSet<>();
    for (Field field : PartyMessages.class.getDeclaredFields()) {
      if (Modifier.isStatic(field.getModifiers()) && field.getType() == int.class && isType(field.getName())) {
        field.setAccessible(true);
        int type = field.getInt(null);
        assertThat(type).as(field.getName()).isBetween(Room.FIRST_EXTENSION_TYPE, 255);
        assertThat(seen.add(type)).as("%s repeats a type", field.getName()).isTrue();
        assertThat(type).as(field.getName() + " is a call signal").isNotEqualTo(CallSignal.TYPE);
        assertThat(type).as(field.getName() + " is a moderation message").isNotEqualTo(RoomService.MODERATION_TYPE);
      }
    }
    assertThat(seen).hasSizeGreaterThanOrEqualTo(12);
  }

  private static boolean isType(String name) {
    return !name.startsWith("ACTION_") && !name.startsWith("MAX_");
  }
}
