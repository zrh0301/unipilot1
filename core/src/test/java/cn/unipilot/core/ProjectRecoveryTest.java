package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.util.*;
import org.junit.Test;

public class ProjectRecoveryTest {
  private final long now = Time.parse("2027-01-06 10:00");
  private final State state = new State();
  private final Event sorting = step("排序算法", -120, 0);

  private Event step(String name, int start, int end) {
    Event e = new Event(name, name, "图书馆", now + start, now + end, 0, 0);
    e.origin = new Origin();
    e.origin.projectTask = true;
    e.origin.group = "ds";
    e.origin.project = "数据结构期末";
    e.origin.order = state.events.size() + 1;
    e.origin.deadline = now + 3000;
    e.origin.lead = 10;
    state.events.add(e);
    state.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
    return e;
  }

  @Test
  public void examFromModelKeepsTopicDurationsAndIgnoresInconsistentTotals() {
    String raw =
        "{'intent':'schedule','tasks':[{'title':'数据结构','longTerm':true,'exam':true,'steps':['排序算法','二叉树'],'stepMinutes':[120,60],'minutes':180,'deadline':'2027-01-15"
            + " 12:00'}]}";
    Secretary.Reply reply = Secretary.parse(raw);
    Secretary.Batch batch =
        Secretary.preview(state, reply.items, null, Collections.emptyMap(), now);
    List<Event> parts = batch.entries();
    assertEquals(2, parts.size());
    assertEquals(120, parts.get(0).end - parts.get(0).start);
    assertEquals(60, parts.get(1).end - parts.get(1).start);
    assertTrue(parts.get(0).title.endsWith("排序算法"));
    assertTrue(parts.get(0).origin.exam);
    assertTrue(Secretary.parse(raw.replace("120,60", "120,70")).items.get(0).stepMinutes.isEmpty());
  }

  @Test
  public void partialSessionResumesTodayAndChangesOnlyOneReminder() {
    Event later = step("图论", 300, 360);
    Secretary.Batch plan = Secretary.resume(state, sorting.id, 40, 0, now);
    assertTrue(plan.isRecovery());
    assertEquals(1, plan.entries().size());
    assertEquals(now - 120, sorting.start);
    State saved = plan.commit(state, now);
    Event moved = saved.event(sorting.id);
    assertEquals(now + 11, moved.start);
    assertEquals(now + 51, moved.end);
    assertEquals(2, saved.events.size());
    assertEquals(100, ProjectPlanner.ongoing(saved).get(0).remaining);
    assertEquals(later.start, saved.event(later.id).start);
    assertEquals(1, saved.event(later.id).version);
    assertFalse(Planner.reminderIsCurrent(saved, sorting.id, 1));
    assertTrue(Planner.reminderIsCurrent(saved, sorting.id, 2));
    assertEquals(
        2,
        saved.alarms.stream()
            .filter(a -> Planner.reminderIsCurrent(saved, a.eventId, a.version))
            .count());
    assertThrows(IllegalStateException.class, () -> plan.commit(saved, now));
  }

  @Test
  public void followOnStepsWaitForTopicButOtherProjectsAndClassesStayPut() {
    Event next = step("图论", 30, 90);
    Event other = step("背单词", 270, 300);
    other.origin.group = "english";
    state.fixed.add(new Fixed("课程", new Window(now + 60, now + 110)));
    Secretary.Batch plan = Secretary.resume(state, sorting.id, 80, 0, now);
    assertEquals(2, plan.entries().size());
    State saved = plan.commit(state, now);
    assertEquals(now + 180, saved.event(sorting.id).start);
    assertEquals(now + 310, saved.event(next.id).start);
    assertEquals(other.start, saved.event(other.id).start);
    assertEquals(1, saved.event(other.id).version);
    assertEquals(60, saved.event(next.id).end - saved.event(next.id).start);
    assertEquals(1, next.version);
  }

  @Test
  public void prefersOneBlockTomorrowAndUsesFragmentsOnlyWhenNecessary() {
    state.availability.add(new Window(now + 20, now + 50));
    state.availability.add(new Window(now + 100, now + 120));
    state.availability.add(new Window(now + 1440, now + 1500));
    Secretary.Batch plan = Secretary.resume(state, sorting.id, 50, 0, now);
    assertEquals(1, plan.entries().size());
    assertEquals(now + 1440, plan.entries().get(0).start);
    sorting.origin.deadline = now + 120;
    plan = Secretary.resume(state, sorting.id, 50, 0, now);
    State saved = plan.commit(state, now);
    assertEquals(2, saved.events.size());
    assertEquals(50, ProjectPlanner.ongoing(saved).get(0).remaining);
    assertEquals(1, ProjectPlanner.ongoing(saved).size());
    assertThrows(
        IllegalArgumentException.class, () -> Secretary.resume(state, sorting.id, 51, 0, now));
    assertEquals(1, state.alarms.size());
    assertEquals(1, sorting.version);
  }

  @Test
  public void respectsTomorrowConstraintDeadlineAndReviewOrder() {
    step("后续", 30, 80);
    Secretary.Batch plan = Secretary.resume(state, sorting.id, 30, now + 1440, now);
    List<Event> review = plan.entries();
    assertEquals(now + 1440, review.get(0).start);
    assertEquals(review.get(0).end, review.get(1).start);
    review.get(0).start = now + 1540;
    review.get(0).end = now + 1570;
    assertThrows(
        IllegalArgumentException.class,
        () -> plan.commitReviewed(state, review, Collections.emptyMap(), now));
    assertEquals(2, state.events.size());
    sorting.origin.deadline = now;
    assertThrows(
        IllegalArgumentException.class, () -> Secretary.resume(state, sorting.id, 30, 0, now));
  }
}
