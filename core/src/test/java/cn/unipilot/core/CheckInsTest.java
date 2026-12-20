package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.*;
import java.util.*;
import org.junit.Test;

public class CheckInsTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);
  final State state = new State();

  long at(int h) {
    return Time.at(day, h, 0);
  }

  Event add(String id, long end) {
    Event e = new Event(id, "读论文", "", end - 60, end, 0, 0);
    e.origin = new Origin();
    e.origin.source = "秘书对话";
    e.origin.group = id;
    e.origin.lead = 5;
    state.events.add(e);
    return e;
  }

  @Test
  public void quietHoursAndVersionedDeduplication() {
    CheckIns p = new CheckIns();
    Event e = add("a", at(22));
    assertNull(p.next(state, at(20), true));
    p.notify = true;
    assertNull(p.due(state, at(22) + 10));
    assertEquals(at(8) + 1440, p.next(state, at(22), true).at);
    long now = at(8) + 1440;
    assertEquals(e, p.due(state, now));
    p.announced(e, now);
    assertNull(p.next(state, now, true));
    assertEquals(e, p.due(state, now));
    p.dismiss(e, now);
    assertNull(p.due(state, now));
    e.version++;
    assertEquals(e, p.due(state, now));
    e.done = true;
    assertNull(p.due(state, now));
  }

  @Test
  public void capSpacingAndEligibility() {
    CheckIns p = new CheckIns();
    p.notify = true;
    Event a = add("a", at(9)), b = add("b", at(10)), c = add("c", at(11)), d = add("d", at(12));
    assertNull(p.due(state, at(9) + 4));
    p.announced(a, at(9) + 30);
    assertEquals(at(10) + 30, p.next(state, at(10) + 5, true).at);
    p.announced(b, at(10) + 31);
    p.announced(c, at(11) + 35);
    assertNull(p.next(state, at(12) + 30, true));
    d.origin.source = "多人出行";
    assertFalse(CheckIns.eligible(d));
    assertTrue(CheckIns.brief(state, at(10), false, false).contains("读论文"));
  }

  @Test
  public void ordinaryFollowUpReplacesOnlyAfterConfirmation() {
    Event old = add("read", at(15));
    state.alarms.add(new Alarm(old.id, old.version, old.start - 5));
    long now = at(15) + 8;
    StudyFollowUp progress = StudyFollowUp.respond(state, StudyFollowUp.select(old), "还差30分钟", now);
    assertEquals(30, progress.minutes);
    Secretary.Batch batch = Secretary.resume(state, old.id, progress.minutes, 0, now);
    assertEquals(at(15), old.end);
    State saved = batch.commitReviewed(state, batch.entries(), Map.of(), now);
    Event next = saved.event(old.id);
    assertEquals(1, saved.events.size());
    assertEquals(2, next.version);
    assertEquals(30, next.end - next.start);
    assertEquals("已废止", saved.alarms.get(0).status);
    assertNull(new CheckIns().due(saved, now));
  }
}
