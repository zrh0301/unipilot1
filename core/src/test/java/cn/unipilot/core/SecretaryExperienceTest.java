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
}
