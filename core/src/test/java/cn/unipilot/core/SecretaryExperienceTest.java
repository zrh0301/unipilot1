package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class SecretaryExperienceTest {
  final LocalDate date = LocalDate.of(2027, 1, 6);
  final long now = Time.at(date, 7, 0);

  Item goal(String title, int days, int minutes) {
    Item i = new Item();
    i.id = i.title = title;
    i.longTerm = true;
    i.deadline = Time.format(Time.at(date.plusDays(days), 22, 0));
    i.minutes = minutes;
    i.profile.dailyMinutes = 120;
    return i;
  }

  @Test
  public void projectsShareOneBudgetWithExistingSessions() {
    State empty = new State();
    State saved =
        Secretary.preview(empty, List.of(goal("写论文", 0, 120)), null, Map.of(), now)
            .commit(empty, now);
    Item a = goal("实验报告", 3, 120), b = goal("程序设计", 4, 120);
    Batch next = Secretary.preview(saved, List.of(b, a), null, Map.of(), now);
    State after = next.commit(saved, now);
    Map<LocalDate, Integer> load = ProjectPlanner.projectLoad(after.events);
    assertEquals(3, load.size());
    assertTrue(load.values().stream().allMatch(n -> n == 120));
    assertTrue(PlanReasons.explain(saved, next, next.entries(), a.profile, now).contains("120 分钟"));
    assertTrue(PlanReasons.overload(saved, next, next.entries(), a.profile).isEmpty());
    b.deadline = Time.format(Time.at(date, 22, 0));
    Batch tight = Secretary.preview(saved, List.of(b), null, Map.of(), now);
    assertTrue(
        PlanReasons.overload(saved, tight, tight.entries(), b.profile).contains("超过每天目标 120 分钟"));
    assertEquals(1, saved.events.size());
  }

  @Test
  public void noPrivateContextInStyleAndNoMissingStepSkipped() {
    Item item = goal("写作", 1, 0);
    item.deadline = "";
    Dialogue.Question question = Dialogue.next(List.of(item), now);
    assertFalse(question.answer("确认"));
    assertTrue(question.answer("明天 22:00"));
    assertTrue(Dialogue.next(List.of(item), now).answer("一个半小时"));
    assertEquals(90, item.minutes);
    assertNull(Dialogue.next(List.of(item), now));
  }

  private Event session(String name, long start, boolean fixed) {
    Event e = new Event(name, name, "", start, start + 30, 0, 0);
    e.origin = new Origin();
    e.origin.source = "秘书对话";
    e.origin.scope = fixed ? "本人指定开始时间" : "允许范围 08:00–22:00";
    e.origin.lead = 5;
    e.origin.group = name;
    return e;
  }

  @Test
  public void interruptionOnlyMovesFlexibleSessionsInOneVersionedOperation() {
    State state = new State();
    Event a = session("读论文", now + 60, false),
        b = session("背单词", now + 120, false),
        locked = session("开会", now + 180, true);
    state.events.addAll(List.of(a, b, locked));
    for (Event e : state.events) state.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
    long end = DayReview.restUntil("临时有事到上午十点", now);
    Batch shift = Secretary.shift(state, new SecretaryProfile(), end, now);
    assertTrue(shift.isShift());
    assertEquals(2, shift.entries().size());
    assertEquals(1, a.version);
    State result = shift.commit(state, now);
    assertEquals(1, result.revision);
    assertEquals(2, result.event(a.id).version);
    assertEquals(1, result.event(locked.id).version);
    assertTrue(result.event(a.id).start >= locked.end + 10);
    assertEquals("已废止", result.alarms.get(0).status);
    assertThrows(IllegalStateException.class, () -> shift.commit(result, now));
    assertThrows(IllegalStateException.class, () -> shift.commit(state, now + 65));
    a.origin.deadline = end;
    assertThrows(
        IllegalArgumentException.class,
        () -> Secretary.shift(state, new SecretaryProfile(), end, now));
    assertEquals(1, b.version);
  }

  @Test
  public void retrospectiveSeparatesUnconfirmedWorkAndComputesPercentages() {
    State s = new State();
    Event e = session("写论文", now + 120, false);
    Event done = session("阅读", now + 60, false);
    done.done = true;
    s.events.addAll(List.of(e, done));
    assertTrue(DayReview.summary(s, now + 240, false).contains("已标记完成 1 项"));
    assertTrue(DayReview.summary(s, now + 240, true).contains("1 项已到结束时间"));
    assertEquals(12, StudyFollowUp.respond(s, null, "写论文完成了60%", now + 240).minutes);
    assertEquals(8, StudyFollowUp.respond(s, null, "写论文还剩25%", now + 240).minutes);
  }

  @Test
  public void recoveryPrefersFamiliarHoursOnTheFirstFeasibleDay() {
    State state = new State();
    Event e = session("读论文", now + 60, false);
    state.events.add(e);
    SecretaryProfile p = new SecretaryProfile();
    p.remember("我喜欢晚上读论文");
    long nextDay = Time.at(date.plusDays(1), 0, 0);
    Batch proposal = Secretary.resume(state, e.id, 36, nextDay, now + 120, p);
    assertEquals(nextDay + 19 * 60, proposal.entries().get(0).start);
    assertEquals(nextDay + 19 * 60 + 36, proposal.commit(state, now + 120).event(e.id).end);
    e.origin.deadline = nextDay + 18 * 60;
    Batch tight = Secretary.resume(state, e.id, 36, nextDay, now + 120, p);
    assertTrue(tight.entries().get(0).end <= e.origin.deadline);
    assertTrue(StudyFollowUp.respond(state, null, "读论文还剩0%", now + 120).finished);
    assertTrue(StudyFollowUp.respond(state, null, "读论文完成了110%", now + 120).pending);
  }
}
