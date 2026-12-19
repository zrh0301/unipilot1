package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class ScheduleRulesTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);
  final long now = Time.at(day, 7, 0);

  long at(int h, int m) {
    return Time.at(day, h, m);
  }

  Event event(String id, int h, int m, int minutes, String group) {
    Event e = new Event(id, id, "", at(h, m), at(h, m) + minutes, 0, 0);
    e.origin = new Origin();
    e.origin.group = group;
    e.origin.source = "秘书对话";
    e.origin.projectTask = group != null;
    e.origin.deadline = at(22, 0);
    e.origin.lead = 10;
    return e;
  }

  Secretary.Item item(String title, int minutes, boolean project) {
    Secretary.Item i = new Secretary.Item();
    i.title = title;
    i.minutes = minutes;
    i.longTerm = project;
    i.deadline = Time.format(at(22, 0));
    return i;
  }

  void safe(State state) {
    for (Event e : state.events) {
      assertEquals(e.title, "", ScheduleRules.conflict(state, e));
      assertTrue(e.end <= at(22, 0));
    }
  }

  @Test
  public void differentTasksNeedTenMinutesBothBeforeAndAfterButSameProjectCanTouch() {
    State s = new State();
    s.events.add(event("first", 9, 0, 60, "math"));
    Event next = event("second", 10, 9, 30, "lab");
    assertFalse(ScheduleRules.conflict(s, next).isEmpty());
    next.start++;
    next.end++;
    assertEquals("", ScheduleRules.conflict(s, next));
    Event before = event("before", 8, 30, 21, "lab");
    assertFalse(ScheduleRules.conflict(s, before).isEmpty());
    before.end--;
    assertEquals("", ScheduleRules.conflict(s, before));
    Event sub = event("child", 10, 0, 30, "math");
    assertEquals("", ScheduleRules.conflict(s, sub));
    sub.origin.group = "";
    assertFalse(ScheduleRules.conflict(s, sub).isEmpty());
  }

  @Test
  public void longerCommuteCountsTowardTransitionWithoutDoubleChargingIt() {
    State s = new State();
    s.events.add(event("first", 9, 0, 60, null));
    Event next = event("second", 10, 20, 30, null);
    next.travelMinutes = 20;
    assertEquals("", ScheduleRules.conflict(s, next));
    next.start--;
    next.end--;
    assertFalse(ScheduleRules.conflict(s, next).isEmpty());
    s.events.clear();
    s.events.add(event("next", 10, 30, 60, null));
    s.events.get(0).travelMinutes = 20;
    Event before = event("previous", 9, 0, 70, null);
    assertEquals("", ScheduleRules.conflict(s, before));
    before.end++;
    assertFalse(ScheduleRules.conflict(s, before).isEmpty());
  }

  @Test
  public void coursesFromBothImportPathsReserveTenMinutesBeforeAndAfter() {
    for (boolean imported : Arrays.asList(false, true)) {
      State s = new State();
      if (imported) {
        Event course = event("高数", 10, 0, 60, "timetable");
        course.origin.source = "AI课表导入";
        s.events.add(course);
      } else s.fixed.add(new Fixed("高数", new Window(at(10, 0), at(11, 0))));
      Event after = event("lab", 11, 9, 30, "lab");
      assertFalse(ScheduleRules.conflict(s, after).isEmpty());
      after.start++;
      after.end++;
      assertEquals("", ScheduleRules.conflict(s, after));
      Event before = event("review", 9, 0, 51, "review");
      assertFalse(ScheduleRules.conflict(s, before).isEmpty());
      before.end--;
      assertEquals("", ScheduleRules.conflict(s, before));
      List<Window> free = Secretary.free(s, day);
      assertFalse(free.stream().anyMatch(w -> w.overlaps(new Window(at(9, 50), at(11, 10)))));
    }
  }

  @Test
  public void mealsProtectBothWorkAndTravelAndRepeatOnLaterDays() {
    State s = new State();
    Event work = event("lab", 12, 10, 30, "lab");
    assertTrue(ScheduleRules.conflict(s, work).contains("午餐"));
    work.start = at(18, 10);
    work.end = at(18, 40);
    assertTrue(ScheduleRules.conflict(s, work).contains("晚餐"));
    work.start = at(13, 5);
    work.end = at(13, 35);
    work.travelMinutes = 10;
    assertTrue(ScheduleRules.conflict(s, work).contains("午餐"));
    work.start = at(13, 10);
    work.end = at(13, 40);
    assertEquals("", ScheduleRules.conflict(s, work));
    work.start += 1440;
    work.end += 1440;
    assertEquals("", ScheduleRules.conflict(s, work));
    work.start -= 30;
    work.end -= 30;
    assertTrue(ScheduleRules.conflict(s, work).contains("午餐"));
    List<Window> free =
        ScheduleRules.free(s, Arrays.asList(new Window(at(11, 30), at(19, 30) + 1440)), null);
    for (Window w : free) assertTrue(ScheduleRules.meals(w.start, w.end).isEmpty());
    assertEquals("", ScheduleRules.conflict(s, event("午餐", 12, 0, 60, null)));
    assertTrue(ScheduleRules.conflict(s, event("午饭后复习", 12, 0, 30, null)).contains("午餐"));
  }

  @Test
  public void wholeBatchHonorsBreaksMealsAndClassCommuteAndCommitsAtomically() {
    State s = new State();
    s.fixed.add(new Fixed("课程", new Window(at(10, 0), at(11, 0))));
    s.availability.add(new Window(at(8, 0), at(22, 0)));
    Secretary.Item math = item("复习高数", 120, true), lab = item("完成操作系统实验", 120, true);
    lab.steps = Arrays.asList("实现代码", "测试代码");
    Secretary.Batch batch =
        Secretary.preview(s, Arrays.asList(math, lab), null, Collections.emptyMap(), now);
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
    State saved = batch.commit(s, now);
    assertEquals(240, saved.events.stream().mapToLong(e -> e.end - e.start).sum());
    assertEquals(saved.events.size(), saved.alarms.size());
    safe(saved);
    List<Event> ordered = new ArrayList<>(saved.events);
    ordered.sort(Comparator.comparingLong(e -> e.start));
    for (int n = 1; n < ordered.size(); n++) {
      Event a = ordered.get(n - 1), b = ordered.get(n);
      if (!a.origin.group.equals(b.origin.group)) assertTrue(b.start - a.end >= 10);
    }
  }

  @Test
  public void oneProjectCanUseConsecutiveSubtasksWithoutInventedBreakMinutes() {
    State s = new State();
    s.availability.add(new Window(at(8, 0), at(10, 0)));
    Secretary.Item lab = item("实验", 120, true);
    lab.steps = Arrays.asList("编码", "测试");
    Secretary.Batch plan =
        Secretary.preview(s, Arrays.asList(lab), null, Collections.emptyMap(), now);
    List<Event> parts = plan.entries();
    assertEquals(2, parts.size());
    assertEquals(parts.get(0).end, parts.get(1).start);
    safe(plan.commit(s, now));
  }

  @Test
  public void mealOnlyOrTransitionOnlyCapacityCannotBeUsedToCompleteAPlan() {
    State s = new State();
    s.availability.add(new Window(at(11, 30), at(13, 30)));
    Secretary.Item lab = item("实验", 61, true);
    assertThrows(
        IllegalArgumentException.class,
        () -> Secretary.preview(s, Arrays.asList(lab), null, Collections.emptyMap(), now));
    Secretary.Item a = item("甲", 60, false), b = item("乙", 60, false);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Secretary.preview(
                new State(),
                Arrays.asList(a, b),
                new Window(at(14, 0), at(16, 0)),
                Collections.emptyMap(),
                now));
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
  }

  @Test
  public void manualConfirmAndRescheduleCannotBypassBreakOrMealRules() {
    State s = new State();
    Event existing = event("existing", 9, 0, 60, "math");
    s.events.add(existing);
    Event next = event("next", 10, 5, 30, "lab");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s,
                s.revision,
                Arrays.asList(next),
                Arrays.asList(next),
                Collections.emptyMap(),
                now));
    Event lunch = event("lunchWork", 12, 10, 30, "lab");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s,
                s.revision,
                Arrays.asList(lunch),
                Arrays.asList(lunch),
                Collections.emptyMap(),
                now));
    Event later = event("later", 14, 0, 30, "lab");
    s.events.add(later);
    s.alarms.add(new Alarm(later.id, later.version, later.reminderAt()));
    Event edit = later.copy();
    edit.start = at(10, 5);
    edit.end = at(10, 35);
    assertThrows(
        IllegalArgumentException.class,
        () -> ScheduleEdits.update(s, edit, Collections.emptyMap(), now));
    assertEquals(2, s.events.size());
    assertEquals(1, s.alarms.size());
    edit.start = at(10, 10);
    edit.end = at(10, 40);
    safe(ScheduleEdits.update(s, edit, Collections.emptyMap(), now));
  }

  @Test
  public void actualTimetableClassesCanRemainAdjacentAndCrossMealHours() {
    State s = new State();
    Event first = event("course1", 11, 0, 60, "timetable");
    first.origin.source = "AI课表导入";
    s.events.add(first);
    Event second = event("course2", 12, 0, 60, "timetable");
    second.origin.source = "AI课表导入";
    assertEquals("", ScheduleRules.conflict(s, second));
    Event task = event("notACourse", 12, 0, 30, "timetable");
    assertFalse(ScheduleRules.conflict(s, task).isEmpty());
  }

  @Test
  public void fixedAppointmentsCannotBypassMealsButDiningCanBeScheduled() {
    StudyPlanner.Request request = new StudyPlanner.Request();
    request.title = "实验";
    request.duration = 30;
    request.fixedStart = at(12, 10);
    assertThrows(
        IllegalArgumentException.class,
        () -> StudyPlanner.preview(new State(), request, null, now));
    request.title = "午餐";
    StudyPlanner.Plan meal = StudyPlanner.preview(new State(), request, null, now);
    assertEquals(at(12, 10), meal.entries().get(0).start);
    State saved = StudyPlanner.commit(new State(), meal, now);
    assertEquals(1, saved.events.size());
    assertEquals(1, saved.alarms.size());
  }

  @Test
  public void legacyTaskProgressAndReplanAlsoReserveMealsAndTransitions() {
    State s = new State();
    Task work = new Task("old", "旧任务", at(22, 0), 160);
    s.tasks.add(work);
    s.fixed.add(new Fixed("课程", new Window(at(10, 0), at(11, 0))));
    s.availability.add(new Window(at(9, 0), at(14, 0)));
    Planner.TaskPlan result = Planner.progress(s, work.id, 160, now);
    assertEquals(0, result.missingMinutes);
    for (Window w : result.blocks) {
      assertTrue(ScheduleRules.meals(w.start, w.end).isEmpty());
      assertFalse(w.overlaps(new Window(at(9, 50), at(11, 10))));
    }
    work.blocks = result.blocks;
    Event meeting = event("meeting", 13, 0, 30, null);
    Planner.Preview changed =
        Planner.preview(s, new Planner.Change(meeting, s.revision, null), now);
    State saved = Planner.commit(s, changed, true, now);
    State isolated = saved.copy();
    isolated.tasks.clear();
    for (Window w : saved.task(work.id).blocks)
      assertEquals(
          w.minutes(), Intervals.minutes(ScheduleRules.free(isolated, Arrays.asList(w), null)));
  }
}
