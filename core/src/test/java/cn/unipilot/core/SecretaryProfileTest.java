package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import com.google.gson.Gson;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class SecretaryProfileTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);

  long at(int h) {
    return Time.at(day, h, 0);
  }

  @Test
  public void defaultsPreferencesAndExplicitRequests() {
    SecretaryProfile p = new SecretaryProfile();
    p.remember("每天09:00到21:00");
    p.remember("我喜欢晚上读论文");
    p.remember("默认提前十五分钟提醒");
    p.remember("目标是毕业");
    SecretaryProfile edited = SecretaryProfile.edit("09:00", "21:00", "15", p.lines());
    assertEquals(p.describe(), edited.describe());
    assertEquals(15, p.lead);
    Secretary.Item item = new Secretary.Item();
    item.title = "阅读论文";
    item.minutes = 60;
    item.profile = p;
    State s = new State();
    Event preferred = Secretary.preview(s, List.of(item), null, Map.of(), at(6)).entries().get(0);
    assertEquals(at(19), preferred.start);
    assertEquals(at(19) - 15, preferred.reminderAt());
    s.events.add(new Event("d", "讨论", "", at(19), at(22), 0, 0));
    assertEquals(
        at(9), Secretary.preview(s, List.of(item), null, Map.of(), at(6)).entries().get(0).start);
    item.start = Time.format(at(8));
    item.leadSpecified = true;
    Event explicit = Secretary.preview(s, List.of(item), null, Map.of(), at(6)).entries().get(0);
    assertEquals(at(8), explicit.start);
    assertEquals(at(8) - 5, explicit.reminderAt());
    assertFalse(new Gson().toJson(item).contains("毕业"));
    assertTrue(p.forget("读论文"));
    assertEquals("", p.preferred(item.title));
  }

  @Test
  public void invalidValuesFailWithoutChangingPreferences() {
    SecretaryProfile p = new SecretaryProfile();
    for (String bad : List.of("提前0分钟提醒", "每天20:00到09:00", "电话13800001234"))
      assertThrows(IllegalArgumentException.class, () -> p.remember(bad));
    assertEquals(new SecretaryProfile().describe(), p.describe());
  }
}
