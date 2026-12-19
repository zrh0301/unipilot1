package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.*;
import java.util.*;
import org.junit.Test;

public class LocalChangeTest {
  private final LocalDate day = LocalDate.of(2027, 1, 6);
  private final State s = Demo.create(day);

  private long at(int h, int m) {
    return Time.at(day, h, m);
  }

  private Planner.Preview correction() {
    Event event = s.events.get(0).copy();
    event.start = at(18, 0);
    event.end = at(19, 0);
    event.travelMinutes = 20;
    return Planner.preview(s, new Planner.Change(event, s.revision, s.inbox.get(0).id), at(14, 45));
  }

  private Task unrelatedConflict() {
    Task t = new Task("unrelated", "其他任务", at(21, 0), 20);
    t.blocks.add(new Window(at(15, 5), at(15, 25)));
    s.tasks.add(t);
    return t;
  }

  @Test
  public void preserveOtherPreexistingConflicts() {
    Task t = unrelatedConflict();
    Planner.Preview p = correction();
    assertEquals(1, p.tasks.size());
    State n = Planner.commit(s, p, true, at(14, 45));
    assertEquals(t.blocks, n.task(t.id).blocks);
  }

  @Test
  public void cancellationDoesNotReplanAnotherConflict() {
    unrelatedConflict();
    Event e = s.events.get(0).copy();
    e.cancelled = true;
    Planner.Preview p = Planner.preview(s, new Planner.Change(e, s.revision, null), at(14, 45));
    assertTrue(p.tasks.isEmpty());
    assertTrue(p.warnings.isEmpty());
  }

  @Test
  public void workThatHasStartedDoesNotGenerateAHypotheticalShortage() {
    Planner.Change c = correction().change;
    Planner.Preview p = Planner.preview(s, c, at(16, 32));
    assertFalse(p.replanAllowed);
    assertTrue(p.tasks.get(0).blocks.isEmpty());
    assertEquals(0, p.tasks.get(0).missingMinutes);
  }

  @Test
  public void undoIgnoresUnrelatedPastWorkAndPreservesDeliveredStatus() {
    Task t = new Task("past", "早读", at(11, 0), 30);
    t.blocks.add(new Window(at(10, 0), at(10, 30)));
    s.tasks.add(t);
    Event other = new Event("other", "另一场活动", "西区", at(16, 0), at(16, 10), 0, 0);
    s.events.add(other);
    s.alarms.add(new Alarm("other", 1, other.departure()));
    State changed = Planner.commit(s, correction(), true, at(14, 45));
    changed.alarms.get(1).status = "本人确认看到";
    State restored = PlanUndo.restore(s, changed, at(14, 46));
    assertEquals(1, restored.event("other").version);
    assertEquals("本人确认看到", restored.alarms.get(1).status);
    assertEquals(3, restored.event(s.events.get(0).id).version);
    assertEquals(1, restored.alarms.stream().filter(a -> a.eventId.equals("other")).count());
    assertEquals(s.tasks.get(0).blocks, restored.tasks.get(0).blocks);
    assertEquals("待处理", restored.inbox.get(0).state);
  }

  @Test
  public void undoDoesNotRestoreWorkThatAlreadyStarted() {
    State changed = Planner.commit(s, correction(), true, at(14, 45));
    assertThrows(IllegalStateException.class, () -> PlanUndo.restore(s, changed, at(16, 20)));
  }

  @Test
  public void confirmationBindsToThePendingInboxMessage() {
    State changed = Planner.commit(s, correction(), true, at(14, 45));
    Planner.Change again =
        new Planner.Change(changed.events.get(0), changed.revision, changed.inbox.get(0).id);
    assertThrows(IllegalStateException.class, () -> Planner.preview(changed, again, at(14, 46)));
    changed.inbox.clear();
    assertThrows(IllegalStateException.class, () -> Planner.preview(changed, again, at(14, 46)));
  }

  @Test
  public void separateTravelAndBufferChangesRequireANewReview() {
    Planner.Preview p = correction();
    p.change.proposed.travelMinutes--;
    p.change.proposed.bufferMinutes++;
    assertThrows(IllegalStateException.class, () -> Planner.commit(s, p, true, at(14, 45)));
  }

  @Test
  public void multipleTasksShareOnlyTheAvailableMinutes() {
    s.tasks.get(0).blocks = List.of(new Window(at(17, 30), at(17, 50)));
    s.tasks.get(0).remainingMinutes = 20;
    Task other = new Task("earlier", "交表", at(20, 40), 20);
    other.blocks.add(new Window(at(17, 50), at(18, 10)));
    s.tasks.add(other);
    Planner.Preview p = correction();
    assertEquals(2, p.tasks.size());
    assertEquals(other.id, p.tasks.get(0).taskId);
    assertEquals(0, p.tasks.get(0).missingMinutes);
    assertEquals(20, p.tasks.get(1).missingMinutes);
    assertTrue(p.tasks.get(1).blocks.isEmpty());
  }
}
