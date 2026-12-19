package cn.unipilot.app;

import static org.junit.Assert.*;

import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

public class SecretaryLiveReplayTest {
  @Test
  public void actualModelResponseSchedulesMultipleTasksAgainstPrivateBusyTime() throws Exception {
    String json;
    try (java.io.InputStream in = getClass().getResourceAsStream("/secretary-live-response.json")) {
      assertNotNull(in);
      json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    Secretary.Reply reply = Secretary.parse(json);
    assertTrue(reply.schedule);
    assertEquals(2, reply.items.size());
    State s = new State();
    long day = Time.parse(reply.items.get(0).date + " 00:00");
    s.fixed.add(new Fixed("PRIVATE_CLASS", new Window(day + 15 * 60, day + 16 * 60)));
    // The archived response has only two one-hour gaps around this class.
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Secretary.preview(s, reply.items, null, Collections.emptyMap(), day - 1440 + 14 * 60));
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
    s.fixed.get(0).window = new Window(day + 13 * 60, day + 14 * 60);
    Secretary.Batch p =
        Secretary.preview(s, reply.items, null, Collections.emptyMap(), day - 1440 + 14 * 60);
    assertEquals(2, p.entries().size());
    assertTrue(s.events.isEmpty());
    for (Event e : p.entries()) {
      assertFalse(e.occupied().overlaps(s.fixed.get(0).window));
      assertEquals("", ScheduleRules.conflict(s, e));
    }
    assertEquals(10, p.entries().get(1).start - p.entries().get(0).end);
    assertEquals(2, p.commit(s, day - 1440 + 14 * 60).alarms.size());
  }

  @Test
  public void followUpKeepsOtherTaskAndChangesOnlyRequestedDuration() throws Exception {
    String json;
    try (java.io.InputStream in =
        getClass().getResourceAsStream("/secretary-followup-response.json")) {
      assertNotNull(in);
      json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    Secretary.Reply reply = Secretary.parse(json);
    assertTrue(reply.schedule);
    assertEquals(2, reply.items.size());
    assertEquals(
        45, reply.items.stream().filter(i -> i.title.contains("高数")).findFirst().get().minutes);
    assertEquals(
        90, reply.items.stream().filter(i -> i.title.contains("报告")).findFirst().get().minutes);
  }
}
