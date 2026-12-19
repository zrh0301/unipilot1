package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class PlannerTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);

  long at(int h, int m) {
    return Time.at(day, h, m);
  }

  Planner.Change change(State s) {
    Event e = s.events.get(0).copy();
    e.start = at(18, 0);
    e.end = at(19, 0);
    e.location = "东区 A201";
    e.travelMinutes = 20;
    return new Planner.Change(e, s.revision, s.inbox.get(0).id);
  }

  @Test
  public void correctionRecoversThirtyMinutesAndKeepsCourse() {
    State s = Demo.create(day);
    Planner.Preview p = Planner.preview(s, change(s), at(14, 45));
    assertEquals(at(17, 30), p.after.departure());
    assertEquals(30, p.tasks.get(0).lostMinutes);
    assertEquals(
        java.util.Arrays.asList(
            new Window(at(16, 0), at(17, 30)), new Window(at(20, 0), at(20, 30))),
        p.tasks.get(0).blocks);
    assertEquals(0, p.tasks.get(0).missingMinutes);
    State n = Planner.commit(s, p, true, at(14, 45));
    assertEquals(1, n.events.size());
    assertEquals(2, n.events.get(0).version);
    assertEquals("已废止", n.alarms.get(0).status);
    assertEquals(s.fixed.get(0).window, n.fixed.get(0).window);
    assertFalse(Planner.reminderIsCurrent(n, s.events.get(0).id, 1));
    assertTrue(Planner.reminderIsCurrent(n, s.events.get(0).id, 2));
    assertEquals("已确认", n.inbox.get(0).state);
  }

  @Test
  public void decliningReplanStillUpdatesMeeting() {
    State s = Demo.create(day);
    State n = Planner.commit(s, Planner.preview(s, change(s), at(14, 45)), false, at(14, 45));
    assertEquals(at(18, 0), n.tasks.get(0).blocks.get(0).end);
    assertEquals(at(18, 0), n.events.get(0).start);
  }

  @Test
  public void remainingTimeIsNotAddedTwice() {
    State s = Demo.create(day);
    s = Planner.commit(s, Planner.preview(s, change(s), at(14, 45)), true, at(14, 45));
    s.availability.get(0).end = at(20, 45);
    Planner.TaskPlan p = Planner.progress(s, s.tasks.get(0).id, 60, at(17, 30));
    assertEquals(15, p.missingMinutes);
    assertEquals(45, Intervals.minutes(p.blocks));
  }

  @Test
  public void staleConfirmationCannotCommitTwice() {
    State s = Demo.create(day);
    Planner.Preview p = Planner.preview(s, change(s), at(14, 45));
    State n = Planner.commit(s, p, true, at(14, 45));
    assertThrows(IllegalStateException.class, () -> Planner.commit(n, p, true, at(14, 45)));
  }

  @Test
  public void crossingDepartureRequiresNewReview() {
    State s = Demo.create(day);
    Planner.Preview p = Planner.preview(s, change(s), at(17, 29));
    assertThrows(IllegalStateException.class, () -> Planner.commit(s, p, false, at(17, 45)));
  }

  @Test
  public void expiredEventDoesNotCreateReminder() {
    State s = Demo.create(day);
    assertThrows(IllegalArgumentException.class, () -> Planner.preview(s, change(s), at(19, 1)));
  }

  @Test
  public void cancellationKeepsNextOccurrence() {
    State s = Demo.create(day);
    Event next = s.events.get(0).copy();
    next.id = "next";
    next.start += 7 * 1440;
    next.end += 7 * 1440;
    s.events.add(next);
    Event cancel = s.events.get(0).copy();
    cancel.cancelled = true;
    State n =
        Planner.commit(
            s,
            Planner.preview(s, new Planner.Change(cancel, 0, null), at(14, 45)),
            true,
            at(14, 45));
    assertFalse(n.event("next").cancelled);
    assertFalse(Planner.reminderIsCurrent(n, cancel.id, 2));
  }

  @Test
  public void unknownTimeIsNotAssumedFree() {
    State s = Demo.create(day);
    s.availability.clear();
    Planner.Preview p = Planner.preview(s, change(s), at(14, 45));
    assertEquals(30, p.tasks.get(0).missingMinutes);
    assertFalse(p.warnings.isEmpty());
  }

  @Test
  public void courseConflictIsReported() {
    State s = Demo.create(day);
    Event e = s.events.get(0).copy();
    e.start = at(15, 30);
    e.end = at(16, 0);
    Planner.Preview p = Planner.preview(s, new Planner.Change(e, 0, null), at(14, 45));
    assertTrue(p.warnings.stream().anyMatch(w -> w.contains("锁定")));
  }

  @Test
  public void alreadyStartedWorkNeedsProgressBeforeReplan() {
    State s = Demo.create(day);
    Planner.Preview p = Planner.preview(s, change(s), at(16, 30));
    assertFalse(p.replanAllowed);
    assertThrows(IllegalStateException.class, () -> Planner.commit(s, p, true, at(16, 30)));
  }

  @Test
  public void subtractionCannotManufactureFreeTime() {
    assertEquals(
        java.util.Arrays.asList(new Window(0, 10), new Window(20, 60), new Window(80, 100)),
        Intervals.subtract(
            java.util.Arrays.asList(new Window(0, 100), new Window(40, 90)),
            java.util.Arrays.asList(new Window(10, 20), new Window(60, 80))));
  }

  @Test
  public void duplicateBlocksCountOnlyOnce() {
    State s = Demo.create(day);
    s.tasks.get(0).blocks.add(new Window(at(16, 30), at(17, 30)));
    assertEquals(30, Planner.preview(s, change(s), at(14, 45)).tasks.get(0).lostMinutes);
  }
}
