package cn.unipilot.app;

import static org.junit.Assert.*;

import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

public class RepeatedLiveReplayTest {
  private Secretary.Reply read(int index) throws Exception {
    try (java.io.InputStream in =
        getClass().getResourceAsStream("/repeat-fixed-response-" + index + ".json")) {
      assertNotNull(in);
      return Secretary.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  @Test
  public void threeActualProviderRepliesCommitOnlyTheirNewTasks() throws Exception {
    State state = new State();
    Set<String> titles = new HashSet<>();
    for (int i = 1; i <= 3; i++) {
      Secretary.Reply reply = read(i);
      assertTrue(reply.schedule);
      assertEquals(1, reply.items.size());
      Secretary.Item item = reply.items.get(0);
      assertTrue(titles.add(item.title));
      long now = Time.parse(item.date + " 00:00") - 120;
      Secretary.Batch p = Secretary.preview(state, reply.items, null, Collections.emptyMap(), now);
      assertEquals(i - 1, state.events.size());
      state = p.commit(state, now);
      assertEquals(i, state.events.size());
      assertEquals(i, state.alarms.size());
    }
    assertEquals(3, titles.size());
  }
}
