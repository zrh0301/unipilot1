package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.util.*;
import org.junit.Test;

public class TimetableTest {
  final long now = Time.parse("2026-08-01 08:00");
  final String monday = "2026-09-07";

  Timetable.Rule rule(String title, int day, String period, String weeks) {
    Timetable.Rule r = new Timetable.Rule();
    r.title = title;
    r.weekday = day;
    r.period = period;
    r.weeks = weeks;
    r.location = "教学楼";
    return r;
  }

  List<Timetable.Bell> bells() {
    return Arrays.asList(
        new Timetable.Bell("2-4", "08:50", "11:25"),
        new Timetable.Bell("2-5", "08:50", "12:15"),
        new Timetable.Bell("6-7", "14:00", "15:40"),
        new Timetable.Bell("6-8", "14:00", "16:35"),
        new Timetable.Bell("6-9", "14:00", "17:25"),
        new Timetable.Bell("11-13", "19:00", "21:25"));
  }

  Timetable.Proposal full() {
    Timetable.Proposal p = new Timetable.Proposal();
    p.rules.add(rule("课程甲", 1, "2-4", "1-4周,7-9周,11-14周"));
    Timetable.Rule night = rule("课程乙", 1, "11-13", "3-4周,7-9周,11-16周");
    night.start = "18:00";
    night.end = "21:00";
    p.rules.add(night);
    p.rules.add(rule("课程丙", 2, "6-8", "3-4周,6-14周"));
    p.rules.add(rule("课程丁", 3, "6-7", "第15周"));
    p.rules.add(rule("课程丁", 3, "6-8", "1-4周,6-14周"));
    p.rules.add(rule("课程戊", 4, "2-4", "1-3周,5-16周"));
    p.rules.add(rule("课程戊", 4, "2-5", "第17周"));
    p.rules.add(rule("课程己", 4, "6-9", "2-3周,5-13周"));
    p.rules.add(rule("课程庚", 4, "11-13", "1-3周,5-11周"));
    p.rules.add(rule("课程辛", 5, "2-4", "1-3周,5-8周"));
    p.rules.add(rule("课程丁", 6, "6-8", "第5周"));
    return p;
  }

  Set<Integer> all(Timetable.Proposal p) {
    Set<Integer> s = new LinkedHashSet<>();
    for (int i = 0; i < p.rules.size(); i++) s.add(i);
    return s;
  }

  @Test
  public void disjointRangesAndOddEvenWeeksAreExact() {
    assertEquals(11, Timetable.weeks("1-4周,7-9周,11-14周").size());
    assertEquals(
        new TreeSet<>(Arrays.asList(3, 5, 7, 9, 11, 13, 15)), Timetable.weeks("2-16周(单周)"));
    assertThrows(IllegalArgumentException.class, () -> Timetable.weeks("4-1周"));
    assertThrows(IllegalArgumentException.class, () -> Timetable.weeks("第0周"));
  }

  @Test
  public void elevenSeparateRulesExpandToNinetyTwoWithoutTruncation() {
    Timetable.Proposal p = full();
    State original = new State();
    Timetable.Preview preview = Timetable.expand(p, all(p), monday, bells(), original, false, now);
    assertEquals(92, preview.total);
    assertEquals(92, preview.events.size());
    assertEquals(0, preview.conflicts);
    assertTrue(original.events.isEmpty());
    State saved = preview.commit(original, true, now);
    assertEquals(92, saved.events.size());
    assertEquals(92, saved.alarms.size());
    Timetable.Preview again = Timetable.expand(p, all(p), monday, bells(), saved, false, now);
    assertEquals(92, again.duplicates);
    assertTrue(again.events.isEmpty());
    assertThrows(IllegalStateException.class, () -> preview.commit(saved, true, now));
  }

  @Test
  public void separateWeekAndSaturdayAdjustmentsStaySeparate() {
    Timetable.Proposal p = full();
    List<Event> list = Timetable.expand(p, all(p), monday, bells(), new State(), false, now).events;
    List<Event> algorithm = new ArrayList<>();
    for (Event e : list) if (e.title.equals("课程丁")) algorithm.add(e);
    assertEquals(15, algorithm.size());
    Event saturday =
        algorithm.stream()
            .filter(e -> e.origin.scope.startsWith("第5周") && e.origin.scope.contains("星期六"))
            .findFirst()
            .get();
    assertEquals("2026-10-10 14:00", Time.format(saturday.start));
    Event shortClass =
        algorithm.stream().filter(e -> e.origin.scope.startsWith("第15周")).findFirst().get();
    assertEquals(100, shortClass.end - shortClass.start);
    Event finalNetwork =
        list.stream()
            .filter(e -> e.title.equals("课程戊") && e.origin.scope.startsWith("第17周"))
            .findFirst()
            .get();
    assertEquals(205, finalNetwork.end - finalNetwork.start);
  }

  @Test
  public void explicitRemarkOverridesOnlyItsOwnCourse() {
    Timetable.Proposal p = full();
    List<Event> list = Timetable.expand(p, all(p), monday, bells(), new State(), false, now).events;
    Event explicit = list.stream().filter(e -> e.title.equals("课程乙")).findFirst().get();
    Event normal = list.stream().filter(e -> e.title.equals("课程庚")).findFirst().get();
    assertEquals("18:00", Time.clock(explicit.start));
    assertEquals("21:00", Time.clock(explicit.end));
    assertEquals("19:00", Time.clock(normal.start));
    assertEquals("21:25", Time.clock(normal.end));
  }

  @Test
  public void missingMondayAndBellTimesAreNeverGuessed() {
    Timetable.Proposal p = full();
    assertThrows(
        IllegalArgumentException.class,
        () -> Timetable.expand(p, all(p), "2026-09-08", bells(), new State(), false, now));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Timetable.expand(p, all(p), monday, Collections.emptyList(), new State(), false, now));
  }

  @Test
  public void endedClassesDuplicatesAndConflictsAreCountedSeparately() {
    Timetable.Proposal p = new Timetable.Proposal();
    p.rules.add(rule("课程甲", 1, "2-4", "1-2"));
    State current = new State();
    current.events.add(
        new Event(
            "other",
            "已有活动",
            "",
            Time.parse("2026-09-14 09:00"),
            Time.parse("2026-09-14 10:00"),
            0,
            0));
    Timetable.Preview preview =
        Timetable.expand(
            p, all(p), monday, bells(), current, false, Time.parse("2026-09-10 10:00"));
    assertEquals(1, preview.past);
    assertEquals(1, preview.conflicts);
    assertEquals(1, preview.events.size());
    State saved = preview.commit(current, false, now);
    assertEquals(2, saved.events.size());
    assertTrue(saved.alarms.isEmpty());
  }

  @Test
  public void modelCannotSupplyFictionalWeeksOrGeneralizeOneRemarkToBellTable() {
    String source = "课程甲 星期一 2-4 周数:1-4周 备注18:00-21:00";
    String row =
        "{\"title\":\"课程甲\",\"weekday\":1,\"period\":\"2-4\",\"weeks\":\"1-4\",\"weeks_evidence\":\"1-4周\",\"start\":\"18:00\",\"end\":\"21:00\"}";
    Timetable.Proposal p =
        Timetable.parse(
            "{\"courses\":["
                + row
                + "],\"section_times\":[{\"period\":\"2-4\",\"start\":\"18:00\",\"end\":\"21:00\"}]}",
            source);
    assertTrue(p.bells.isEmpty());
    assertEquals("18:00", p.rules.get(0).start);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Timetable.parse(
                "{\"courses\":[" + row.replace("\"weeks\":\"1-4\"", "\"weeks\":\"1-16\"") + "]}",
                source));
  }

  @Test
  public void mergedCellWeekdayMismatchIsRejected() {
    String source =
        "【星期一】\n"
            + "[x92 y100]2-4\n"
            + "[x154 y100]课程甲\n"
            + "[x356 y100]周数:1-2周\n"
            + "【星期二】\n"
            + "[x92 y150]6-8\n"
            + "[x154 y150]课程乙\n"
            + "[x356 y150]周数:3-4周";
    String wrong =
        "{\"courses\":[{\"title\":\"课程甲\",\"weekday\":2,\"period\":\"2-4\",\"weeks\":\"1-2\",\"weeks_evidence\":\"1-2周\"}]}";
    assertThrows(IllegalArgumentException.class, () -> Timetable.parse(wrong, source));
  }

  @Test
  public void aCourseCannotBorrowAnotherCoursesExplicitClock() {
    String source =
        "【星期一】\n"
            + "[x92 y100]2-4\n"
            + "[x154 y100]课程甲\n"
            + "[x356 y100]周数:1-2周\n"
            + "[x92 y150]11-13\n"
            + "[x154 y150]课程乙\n"
            + "[x356 y150]周数:3-4周/备注18:00-21:00";
    String wrong =
        "{\"courses\":[{\"title\":\"课程甲\",\"weekday\":1,\"period\":\"2-4\",\"weeks\":\"1-2\",\"weeks_evidence\":\"1-2周\",\"start\":\"18:00\",\"end\":\"21:00\"}]}";
    assertThrows(IllegalArgumentException.class, () -> Timetable.parse(wrong, source));
  }
}
