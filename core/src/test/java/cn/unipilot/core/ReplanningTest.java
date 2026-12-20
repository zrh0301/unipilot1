package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class ReplanningTest {
  private final LocalDate day = LocalDate.of(2027, 1, 6);
  private final long now = at(16, 17);
  private final Window slot = new Window(at(16, 31), at(18, 0));
  private final State state = new State();
  private final Event reminder = new Event("old", "提醒自测", "本机", at(16, 18), at(16, 21), 0, 1);

  public ReplanningTest() {
    state.events.add(reminder);
    state.alarms.add(new Alarm(reminder.id, reminder.version, reminder.departure()));
  }

  long at(int hour, int minute) {
    return Time.at(day, hour, minute);
  }

  private Item reading() {
    return Replanning.simple("16：30 开始读论文，大概 1 个小时", now, slot);
  }

  @Test
  public void oneMinuteDifferenceFindsAdjacentGapWithoutMovingExistingCalendar() {
    Item task = reading();
    assertEquals("读论文", task.title);
    assertEquals(60, task.minutes);
    assertEquals(Time.format(at(16, 30)), task.start);
    List<Item> tasks = List.of(task);
    assertThrows(
        IllegalArgumentException.class, () -> Secretary.preview(state, tasks, slot, Map.of(), now));
    assertThrows(
        IllegalArgumentException.class, () -> Secretary.preview(state, tasks, null, Map.of(), now));
    List<Replanning.Option> options =
        Replanning.options(state, tasks, slot, null, Map.of(), now, List.of(), Set.of());
    assertFalse(options.isEmpty());
    Event first = options.get(0).batch.entries().get(0);
    assertEquals(slot.start, first.start);
    assertEquals(at(17, 31), first.end);
    assertTrue(reminder.active());
    assertEquals(Time.format(at(16, 30)), task.start);
    task.deadline = Time.format(at(17, 30));
    assertTrue(
        Replanning.options(state, tasks, slot, null, Map.of(), now, List.of(), Set.of()).isEmpty());
  }

  @Test
  public void cancelAndReplaceIsAtomicAndRejectsStaleOrInvalidEdits() {
    Batch plan = Secretary.previewChange(state, reminder, List.of(reading()), null, Map.of(), now);
    assertEquals(at(16, 30), plan.entries().get(0).start);
    assertTrue(reminder.active());
    assertEquals("待调度", state.alarms.get(0).status);
    State changed = state.copy();
    changed.revision++;
    assertThrows(IllegalStateException.class, () -> plan.commit(changed, now));
    Event invalid = plan.entries().get(0).copy();
    invalid.end = invalid.start;
    assertThrows(
        IllegalArgumentException.class,
        () -> plan.commitReviewed(state, List.of(invalid), Map.of(), now));
    assertTrue(reminder.active());
    State saved = plan.commitReviewed(state, plan.entries(), Map.of(), now);
    assertTrue(saved.event("old").cancelled);
    assertEquals("已废止", saved.alarms.get(0).status);
    assertEquals(2, saved.events.size());
    assertTrue(saved.events.get(1).active());
    assertEquals("读论文", saved.events.get(1).title);
  }

  @Test
  public void cancellationRequiresDirectCommandAndDoesNotTouchProtectedEvents() {
    assertEquals("提醒自测", Replanning.cancelTitle("优先读论文，删除 提醒自测"));
    assertEquals("提醒自测", Replanning.cancelTitle("取消「提醒自测」"));
    for (String value : List.of("不要删除提醒自测", "可以删除提醒自测吗？", "删除提醒自测吗", "请问如何取消提醒自测"))
      assertEquals("", Replanning.cancelTitle(value));
    assertNull(Replanning.simple("16:30取消会议，1小时", now, slot));
    assertNull(Replanning.simple("16:30开始读论文", now, slot));
    Batch cancelOnly = Secretary.previewChange(state, reminder, List.of(), null, Map.of(), now);
    assertTrue(cancelOnly.commit(state, now).event("old").cancelled);
    reminder.origin = new Origin();
    reminder.origin.projectTask = true;
    assertThrows(
        IllegalArgumentException.class,
        () -> Secretary.previewChange(state, reminder, List.of(), null, Map.of(), now));
    assertTrue(reminder.active());
  }

  @Test
  public void singleFollowUpsReplaceOnlyWhatWasChanged() {
    Item first = reading();
    first.deadline = Time.format(at(20, 0));
    first.place = "图书馆";
    Item second = Replanning.adjust(first, "改到下午五点", now, 0);
    assertEquals(Time.format(at(17, 0)), second.start);
    assertEquals(60, second.minutes);
    Item shortRead = Replanning.adjust(second, "缩短到45分钟", now, 0);
    assertEquals(45, shortRead.minutes);
    assertEquals(second.start, shortRead.start);
    assertEquals("图书馆", shortRead.place);
    assertEquals(first.deadline, shortRead.deadline);
    Item later = Replanning.adjust(shortRead, "推迟半小时", now, at(16, 31));
    assertEquals(Time.format(at(17, 1)), later.start);
    assertNull(Replanning.adjust(first, "不要改到下午五点", now, 0));
    assertNull(Replanning.adjust(first, "改到三点", now, 0));
    assertNull(Replanning.adjust(first, "改到17:00可以吗", now, 0));
    assertEquals(60, first.minutes);
    assertEquals(Time.format(at(16, 30)), first.start);
    assertEquals("读论文", Replanning.simple("明天下午五点读论文一小时", now, null).title);
  }

  @Test
  public void keepsPriorityAndFindsTimeAfterAnotherDraftIncludingTheGap() {
    Item priority = reading();
    Item other = reading();
    other.title = "写笔记";
    other.minutes = 20;
    List<Replanning.Option> choices =
        Replanning.options(
            state, List.of(priority, other), null, reminder, Map.of(), now, List.of(), Set.of());
    assertFalse(choices.isEmpty());
    assertEquals(priority.start, choices.get(0).items.get(0).start);
    assertEquals(Time.format(at(17, 40)), choices.get(0).items.get(1).start);
    assertTrue(reminder.active());
  }

  @Test
  public void noRepeatWhenReplanningAndTomorrowIsOfferedOnlyWithoutAnEarlierDeadline() {
    Item task = reading();
    List<Replanning.Option> choices =
        Replanning.options(
            state,
            List.of(task),
            slot,
            null,
            Map.of(),
            now,
            List.of(),
            Set.of(slot.start, at(17, 0)));
    assertFalse(choices.isEmpty());
    assertTrue(choices.get(0).release);
    for (Replanning.Option choice : choices) {
      long start = choice.batch.entries().get(0).start;
      assertNotEquals(slot.start, start);
      assertNotEquals(at(17, 0), start);
    }
    state.events.add(new Event("busy", "工作", "", at(16, 31), at(22, 0), 0, 0));
    choices =
        Replanning.options(state, List.of(task), slot, null, Map.of(), now, List.of(), Set.of());
    assertEquals(1, choices.size());
    assertEquals(at(16, 30) + 1440, choices.get(0).batch.entries().get(0).start);
    assertTrue(choices.get(0).label.contains("明天"));
    task.deadline = Time.format(at(20, 0));
    assertTrue(
        Replanning.options(state, List.of(task), slot, null, Map.of(), now, List.of(), Set.of())
            .isEmpty());
  }
}
