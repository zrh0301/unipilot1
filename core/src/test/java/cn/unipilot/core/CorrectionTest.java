package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import java.util.*;
import org.junit.Test;

public class CorrectionTest {
  long now = Time.parse("2027-01-05 08:00");

  private Item draft() {
    Item i = new Item();
    i.title = "写论文";
    i.start = "2027-01-05 14:00";
    i.date = "2027-01-05";
    i.minutes = 60;
    i.place = "图书馆";
    i.deadline = "2027-01-08 22:00";
    return i;
  }

  @Test
  public void onlyChangeTheRequestedField() {
    Item original = draft();
    Item i = Correction.parse("那就多写半个小时").apply(original, now);
    assertEquals(90, i.minutes);
    assertEquals(60, original.minutes);
    i = Correction.parse("那个推迟半小时").apply(i, now);
    assertEquals("2027-01-05 14:30", i.start);
    i = Correction.parse("改到明天吧").apply(i, now);
    assertEquals("2027-01-06 14:30", i.start);
    i = Correction.parse("刚才说错了，是下午四点半").apply(i, now);
    assertEquals("2027-01-06 16:30", i.start);
    assertEquals("图书馆", i.place);
    assertEquals(original.deadline, i.deadline);
    assertEquals(90, i.minutes);
    Item j = Correction.parse("还是明天上午吧").apply(i, now);
    assertEquals("", j.start);
    assertEquals("2027-01-06 08:00", j.from);
    assertEquals("2027-01-06 12:00", j.until);
    assertTrue(Correction.parse("英语先不学了").matches("复习英语"));
    assertTrue(Correction.parse("那个往后挪一下").needsDelay());
    assertTrue(Correction.parse("把论文改成45分钟，其他不变").matches("写论文"));
    assertTrue(Correction.undo("算了，恢复刚才那个"));
  }

  @Test
  public void noSilentGuessOrInvalidDuration() {
    for (String text :
        List.of("不要改到下午五点", "不要把英语推迟半小时", "提前十分钟提醒我", "多写半小时吗？", "优先读论文，删除提醒自测", "把英语改到明天，论文延长半小时"))
      assertNull(text, Correction.parse(text));
    assertThrows(
        IllegalArgumentException.class, () -> Correction.parse("改到三点").apply(draft(), now));
    assertThrows(
        IllegalArgumentException.class, () -> Correction.parse("缩短一小时").apply(draft(), now));
  }

  @Test
  public void savedEditRetainsIdentityAndCannotReplaceAnotherOrStaleEvent() {
    Item task = draft();
    State s =
        Secretary.preview(new State(), List.of(task), null, Map.of(), now).commit(new State(), now);
    Event e = s.events.get(0).copy();
    e.start += 30;
    e.end += 30;
    Batch batch = Secretary.previewEdit(s, e, now);
    assertNotEquals(e.start, s.events.get(0).start);
    State updated = batch.commit(s, now);
    assertEquals(1, updated.events.size());
    assertEquals(e.version + 1, updated.event(e.id).version);
    assertEquals("已废止", updated.alarms.get(0).status);
    assertEquals(e.reminderAt(), updated.alarms.get(1).at);
    assertThrows(IllegalStateException.class, () -> batch.commit(updated, now));
    e.id = "another";
    assertThrows(
        IllegalStateException.class, () -> batch.commitReviewed(s, List.of(e), Map.of(), now));
  }
}
