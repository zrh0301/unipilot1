package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class ProjectPlannerTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);

  long at(int d, int h, int m) {
    return Time.at(day.plusDays(d), h, m);
  }

  final long now = at(0, 7, 0);

  Secretary.Item goal(String title, int minutes, int days) {
    Secretary.Item item = new Secretary.Item();
    item.title = title;
    item.minutes = minutes;
    item.longTerm = true;
    item.deadline = Time.format(at(days, 20, 0));
    return item;
  }

  @Test
  public void splitByDayWithStudyStepsAndReserveTravelCoursesAndOtherTasks() {
    State s = new State();
    s.fixed.add(new Fixed("上课", new Window(at(0, 8, 0), at(0, 10, 0))));
    s.events.add(new Event("club", "例会", "", at(0, 10, 30), at(0, 11, 30), 30, 0));
    Task work = new Task("old", "报告", at(0, 18, 0), 60);
    work.blocks.add(new Window(at(0, 11, 30), at(0, 12, 30)));
    s.tasks.add(work);
    Secretary.Item math = goal("复习高数", 240, 6);
    Secretary.Batch batch =
        Secretary.preview(s, Arrays.asList(math), null, Collections.emptyMap(), now);
    assertTrue(s.alarms.isEmpty());
    assertEquals(1, s.events.size());
    List<Event> entries = batch.entries();
    assertTrue(entries.size() >= 3);
    assertTrue(entries.get(0).start >= at(0, 12, 30));
    assertEquals(240, entries.stream().mapToLong(e -> e.end - e.start).sum());
    assertEquals(
        2, entries.stream().map(e -> Time.format(e.start).substring(0, 10)).distinct().count());
    assertTrue(entries.stream().anyMatch(e -> e.title.contains("错题")));
    State saved = batch.commitReviewed(s, entries, Collections.emptyMap(), now);
    assertEquals(entries.size(), saved.alarms.size());
    assertEquals(1, saved.tasks.size());
    assertEquals(1, ProjectPlanner.ongoing(saved).size());
    assertEquals(240, ProjectPlanner.ongoing(saved).get(0).remaining);
    StudyPlanner.finish(saved, entries.get(0).id, 1, now);
    assertEquals(1, ProjectPlanner.ongoing(saved).get(0).done);
    assertEquals(180, ProjectPlanner.ongoing(saved).get(0).remaining);
    for (int i = 1; i < entries.size(); i++) StudyPlanner.finish(saved, entries.get(i).id, 1, now);
    assertTrue(ProjectPlanner.ongoing(saved).isEmpty());
  }

  @Test
  public void ddlOrderAndCustomStepsSurviveMixedCalendarBatch() {
    State s = new State();
    Secretary.Item later = goal("复习高数", 180, 6), soon = goal("操作系统实验", 120, 1);
    soon.steps = Arrays.asList("搭建环境", "运行测试");
    Secretary.Item fixed = new Secretary.Item();
    fixed.title = "例会";
    fixed.minutes = 60;
    fixed.start = Time.format(at(0, 8, 0));
    Secretary.Batch batch =
        Secretary.preview(s, Arrays.asList(later, soon, fixed), null, Collections.emptyMap(), now);
    State result = batch.commit(s, now);
    List<ProjectPlanner.Project> opened = ProjectPlanner.ongoing(result);
    assertEquals(2, opened.size());
    assertEquals("操作系统实验", opened.get(0).title);
    assertEquals(at(0, 9, 10), opened.get(0).steps.get(0).start);
    assertTrue(opened.get(0).steps.get(1).title.contains("运行测试"));
    for (Event e : result.events) {
      assertTrue(ContextHub.conflict(result, e.occupied(), e.id).isEmpty());
      if (e.origin.projectTask) assertTrue(e.end <= e.origin.deadline);
    }
    assertEquals(result.events.size(), result.alarms.size());
    assertThrows(IllegalStateException.class, () -> batch.commit(result, now));
  }

  @Test
  public void respectsExplicitAvailabilityAndDoesNotPartiallySaveImpossibleLoad() {
    State s = new State();
    s.availability.add(new Window(at(1, 9, 0), at(1, 9, 45)));
    s.availability.add(new Window(at(2, 13, 0), at(2, 13, 45)));
    Secretary.Item goal = goal("系统实验", 90, 3);
    List<Event> parts =
        Secretary.preview(s, Arrays.asList(goal), null, Collections.emptyMap(), now).entries();
    assertEquals(90, parts.stream().mapToLong(e -> e.end - e.start).sum());
    for (Event e : parts)
      assertTrue(s.availability.stream().anyMatch(w -> w.start <= e.start && w.end >= e.end));
    goal.minutes = 120;
    assertThrows(
        IllegalArgumentException.class,
        () -> Secretary.preview(s, Arrays.asList(goal), null, Collections.emptyMap(), now));
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
  }

  @Test
  public void deadlineMissingIsAQuestionAndRepeatedCourseIsNotAProject() {
    Secretary.Item i = goal("操作系统实验", 240, 4);
    i.deadline = "";
    assertTrue(Secretary.missing(Arrays.asList(i)).contains("截止"));
    State s = new State();
    Event course = new Event("course", "高等数学", "", at(0, 8, 0), at(0, 9, 0), 0, 0);
    course.origin = new Origin();
    course.origin.total = 48;
    course.origin.group = "spring";
    s.events.add(course);
    assertTrue(ProjectPlanner.ongoing(s).isEmpty());
  }

  @Test
  public void todayIncludesInProgressButSkipsFinishedCancelledAndTomorrow() {
    State s = new State();
    Event e = new Event("now", "正在进行", "", at(0, 6, 0), at(0, 8, 0), 0, 0);
    s.events.add(e);
    s.events.add(new Event("before", "已过", "", at(0, 5, 0), now, 0, 0));
    s.events.add(new Event("next", "今天的讲座", "", at(0, 14, 0), at(0, 15, 0), 0, 0));
    s.events.add(new Event("tomorrow", "明天", "", at(1, 8, 0), at(1, 9, 0), 0, 0));
    s.events.add(new Event("cancel", "取消", "", at(0, 18, 0), at(0, 19, 0), 0, 0));
    s.event("cancel").cancelled = true;
    s.fixed.add(new Fixed("课程", new Window(at(0, 12, 0), at(0, 13, 0))));
    List<ProjectPlanner.Todo> list = ProjectPlanner.today(s, now);
    assertEquals(3, list.size());
    assertEquals("正在进行", list.get(0).title);
    assertEquals("课程", list.get(1).title);
    assertEquals("今天的讲座", list.get(2).title);
  }

  @Test
  public void controlledImportReadsChineseCsvAndDoesNotSilentlyDropBadRows() {
    List<Secretary.Item> items =
        ProjectPlanner.parseRows(
            "任务名称,截止时间,预计分钟\n复习高数,2027-01-09 20:00,180\n系统实验，2027-01-08 18:30，90");
    assertEquals(2, items.size());
    assertEquals(90, items.get(1).minutes);
    assertEquals("2027-01-09 20:00", items.get(0).deadline);
    assertThrows(
        IllegalArgumentException.class,
        () -> ProjectPlanner.parseRows("复习高数,2027-01-09 20:00,180\n实验,明天,120"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ProjectPlanner.parseRows("复习高数,2027-01-09 20:00,60\n复习高数,2027-01-09 20:00,60"));
  }

  @Test
  public void stepContentUsesMorningAndEveningWithoutFixingTheDailyClock() {
    Secretary.Item item = goal("期末复习", 240, 6);
    item.steps = Arrays.asList("理解和推导定理", "背诵定义", "编写验证代码", "记忆公式");
    State state = new State();
    state.fixed.add(new Fixed("早课", new Window(at(0, 8, 0), at(0, 10, 0))));
    List<Event> entries =
        Secretary.preview(state, Arrays.asList(item), null, Collections.emptyMap(), now).entries();
    assertEquals(4, entries.size());
    assertEquals(at(0, 10, 10), entries.get(0).start);
    assertEquals(at(0, 19, 0), entries.get(1).start);
    assertEquals(at(1, 8, 0), entries.get(2).start);
    assertEquals(at(1, 19, 0), entries.get(3).start);
    assertEquals(240, entries.stream().mapToLong(e -> e.end - e.start).sum());
    assertTrue(state.events.isEmpty());
  }

  @Test
  public void periodPreferenceYieldsToAvailabilityTravelDeadlineAndStepOrder() {
    Secretary.Item item = goal("实验", 120, 2);
    item.steps = Arrays.asList("背诵概念", "编码实现");
    item.travel = 10;
    State state = new State();
    state.availability.add(new Window(at(0, 9, 0), at(0, 10, 10)));
    state.availability.add(new Window(at(1, 15, 0), at(1, 16, 10)));
    List<Event> entries =
        Secretary.preview(state, Arrays.asList(item), null, Collections.emptyMap(), now).entries();
    assertEquals(at(0, 9, 10), entries.get(0).start);
    assertEquals(at(1, 15, 10), entries.get(1).start);
    assertEquals(120, entries.stream().mapToLong(e -> e.end - e.start).sum());
    State saved =
        Secretary.preview(state, Arrays.asList(item), null, Collections.emptyMap(), now)
            .commit(state, now);
    for (Event e : saved.events) {
      assertTrue(ContextHub.conflict(saved, e.occupied(), e.id).isEmpty());
      assertTrue(e.end <= e.origin.deadline);
    }
    State tight = new State();
    tight.availability.add(new Window(at(0, 8, 0), at(0, 10, 0)));
    item.travel = 0;
    entries =
        Secretary.preview(tight, Arrays.asList(item), null, Collections.emptyMap(), now).entries();
    assertEquals(2, entries.size());
    assertTrue(entries.get(0).end <= entries.get(1).start);
    assertEquals(at(0, 10, 0), entries.get(1).end);
  }

  @Test
  public void afternoonUploadPrefersNextMorningWhenDeadlineHasRoom() {
    Secretary.Item item = goal("理解数学定理", 120, 4);
    item.steps = Arrays.asList("推导定理", "解题练习");
    long afternoon = at(0, 15, 0);
    List<Event> entries =
        Secretary.preview(new State(), Arrays.asList(item), null, Collections.emptyMap(), afternoon)
            .entries();
    assertEquals(at(1, 8, 0), entries.get(0).start);
    assertEquals(entries.get(0).end, entries.get(1).start);
    item.deadline = Time.format(at(0, 20, 0));
    entries =
        Secretary.preview(new State(), Arrays.asList(item), null, Collections.emptyMap(), afternoon)
            .entries();
    assertEquals(120, entries.stream().mapToLong(e -> e.end - e.start).sum());
    assertTrue(entries.get(entries.size() - 1).end <= at(0, 20, 0));
  }

  @Test
  public void thirtyHourRevisionFinishesInTenStudyDaysEvenWithAMonthAvailable() {
    Secretary.Item i = goal("期末考试复习", 30 * 60, 30);
    State state = new State();
    State saved =
        Secretary.preview(state, Arrays.asList(i), null, Collections.emptyMap(), now)
            .commit(state, now);
    Map<String, Long> minutes = new TreeMap<>();
    for (Event e : saved.events) {
      minutes.merge(Time.format(e.start).substring(0, 10), e.end - e.start, Long::sum);
      assertEquals(Time.parse(i.deadline), e.origin.deadline);
      assertTrue(e.end <= at(9, 22, 0));
    }
    assertEquals(10, minutes.size());
    assertTrue(minutes.values().stream().allMatch(value -> value == 180));
    assertEquals(saved.events.size(), saved.alarms.size());
  }

  @Test
  public void longChaptersShareDayBoundariesWithoutLosingTheirBudgets() {
    Secretary.Item i = goal("考研数学", 1800, 30);
    i.steps = Arrays.asList("极限", "积分", "微分", "级数");
    i.stepMinutes = Collections.nCopies(4, 450);
    List<Event> plan = ProjectPlanner.split(new State(), i, now);
    assertEquals(at(9, 11, 0), plan.get(plan.size() - 1).end);
    for (String topic : i.steps) {
      assertEquals(
          450,
          plan.stream().filter(e -> e.title.endsWith(topic)).mapToLong(e -> e.end - e.start).sum());
    }
  }

  @Test
  public void twoHoursOfSortingStayTogetherEvenIfTheFirstMorningHasOnlyOneHour() {
    State s = new State();
    s.availability.add(new Window(at(0, 8, 0), at(0, 9, 0)));
    s.availability.add(new Window(at(1, 8, 0), at(1, 11, 0)));
    Secretary.Item i = goal("复习数据结构", 180, 10);
    i.steps = Arrays.asList("排序算法", "图遍历");
    i.stepMinutes = Arrays.asList(120, 60);
    List<Event> plan = ProjectPlanner.split(s, i, now);
    assertEquals(2, plan.size());
    assertTrue(plan.get(0).title.contains("排序算法"));
    assertEquals(at(1, 8, 0), plan.get(0).start);
    assertEquals(at(1, 10, 0), plan.get(0).end);
    assertTrue(plan.get(1).title.contains("图遍历"));
    assertEquals(plan.get(0).end, plan.get(1).start);
    assertEquals(at(1, 11, 0), plan.get(1).end);
    List<Event> implicit = ProjectPlanner.split(s, goal("学习排序算法", 120, 10), now);
    assertEquals(at(1, 8, 0), implicit.get(0).start);
    assertEquals(at(1, 10, 0), implicit.get(implicit.size() - 1).end);
    i.steps = Arrays.asList("排序算法", "排序算法", "图遍历");
    i.stepMinutes = Arrays.asList(60, 60, 60);
    List<Event> repeated = ProjectPlanner.split(s, i, now);
    assertEquals(120, repeated.get(0).end - repeated.get(0).start);
  }

  @Test
  public void examLeavesADayToCatchUpUnlessThereIsNoEarlierCapacity() {
    for (boolean byName : new boolean[] {true, false}) {
      Secretary.Item i = goal(byName ? "期末复习" : "数据结构", 120, 1);
      i.exam = !byName;
      i.steps = Collections.singletonList("排序算法");
      long afternoon = at(0, 14, 0);
      Event first = ProjectPlanner.split(new State(), i, afternoon).get(0);
      assertTrue(first.end <= at(0, 20, 0));
      assertEquals(at(1, 20, 0), first.origin.deadline);
      State tight = new State();
      tight.availability.add(new Window(at(1, 9, 0), at(1, 11, 0)));
      Event last = ProjectPlanner.split(tight, i, afternoon).get(0);
      assertEquals(at(1, 9, 0), last.start);
      assertEquals(at(1, 11, 0), last.end);
    }
  }

  @Test
  public void whenOnlyFragmentsFitTheyKeepTheCorrectTopicAndDuration() {
    Secretary.Item i = goal("期末复习", 180, 1);
    i.steps = Arrays.asList("排序算法", "图遍历");
    i.stepMinutes = Arrays.asList(120, 60);
    State s = new State();
    s.availability.add(new Window(at(0, 8, 0), at(0, 9, 0)));
    s.availability.add(new Window(at(0, 13, 0), at(0, 14, 0)));
    s.availability.add(new Window(at(1, 9, 0), at(1, 10, 0)));
    List<Event> plan = ProjectPlanner.split(s, i, now);
    assertEquals(3, plan.size());
    assertTrue(plan.get(0).title.contains("排序算法"));
    assertTrue(plan.get(1).title.contains("排序算法"));
    assertTrue(plan.get(2).title.contains("图遍历"));
    assertEquals(180, plan.stream().mapToLong(e -> e.end - e.start).sum());
  }

  @Test
  public void explicitPeriodFromConversationOverridesContentClassification() {
    Secretary.Item item = goal("实验", 120, 3);
    item.steps = Arrays.asList("编码实现", "背诵原理");
    item.stepPeriods = Arrays.asList("evening", "morning");
    List<Event> entries =
        Secretary.preview(new State(), Arrays.asList(item), null, Collections.emptyMap(), now)
            .entries();
    assertEquals(at(0, 19, 0), entries.get(0).start);
    assertEquals(at(1, 8, 0), entries.get(1).start);
  }

  @Test
  public void smallGapDoesNotSplitFullSessionsAndTightWindowsKeepEveryMinute() {
    State s = new State();
    s.fixed.add(new Fixed("实验课", new Window(at(0, 8, 17), at(0, 10, 0))));
    Secretary.Item math = goal("复习高数", 240, 4);
    List<Event> planned =
        Secretary.preview(s, Arrays.asList(math), null, Collections.emptyMap(), now).entries();
    assertEquals(4, planned.size());
    assertEquals(at(0, 10, 10), planned.get(0).start);
    State limited = new State();
    limited.availability.add(new Window(at(0, 8, 1), at(0, 10, 1)));
    Secretary.Item lab = goal("完成实验", 120, 1);
    List<Event> tight =
        Secretary.preview(limited, Arrays.asList(lab), null, Collections.emptyMap(), now).entries();
    assertEquals(120, tight.stream().mapToLong(e -> e.end - e.start).sum());
    assertEquals(at(0, 10, 1), tight.get(tight.size() - 1).end);
  }
}
