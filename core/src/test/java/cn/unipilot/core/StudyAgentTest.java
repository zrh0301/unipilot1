package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.time.*;
import java.util.*;
import org.junit.Test;

public class StudyAgentTest {
  final State local = new State();
  final LocalDate day = LocalDate.of(2026, 12, 17);
  final long now = Time.at(day.minusDays(1), 10, 0);
  final StudyAgent a = new StudyAgent();

  long at(int hour, int min) {
    return Time.at(day, hour, min);
  }

  void say(String s) {
    a.reply(s, true, local, now);
  }

  @Test
  public void aVoiceTurnThenTwoAnswersKeepEarlierFacts() {
    say("明晚跑步");
    assertTrue(a.outdoor);
    assertEquals(StudyAgent.Need.DURATION, a.need(local));
    say("半小时，提前十五分钟提醒我");
    assertEquals(StudyAgent.Need.CITY, a.need(local));
    say("北京");
    StudyPlanner.Request r = a.asRequest(local);
    assertEquals("跑步", r.title);
    assertEquals("北京", r.city);
    assertEquals(30, r.duration);
    assertEquals(15, r.lead);
    assertEquals(new Window(at(18, 0), at(22, 0)), r.window);
  }

  @Test
  public void liveDateWorksButImportedTomorrowNeedsReview() {
    a.reply("明晚七点去复习高数一小时", false, local, now);
    assertEquals(StudyAgent.Need.WHEN, a.need(local));
    say("2026年12月17日 19:00");
    assertEquals(at(19, 0), a.asRequest(local).fixedStart);
    assertEquals("60", a.duration);
  }

  @Test
  public void fullSentenceUnderstandsTravelReminderAndFixedTime() {
    say("明天下午三点半复习高数一个半小时，走路十分钟，提前二十分钟提醒");
    StudyPlanner.Request r = a.asRequest(local);
    assertEquals(at(15, 30), r.fixedStart);
    assertEquals(90, r.duration);
    Event e = StudyPlanner.preview(local, r, null, now).entries().get(0);
    assertEquals(at(15, 0), e.reminderAt());
    assertEquals(at(17, 0), e.end);
  }

  @Test
  public void morningAndEveningWithoutAClockAreSuggestions() {
    say("明天下午复习高数一小时");
    assertEquals("复习高数", a.title);
    assertEquals("60", a.duration);
    assertEquals(new Window(at(14, 0), at(18, 0)), a.asRequest(local).window);
    say("改到晚上七点");
    assertEquals(at(19, 0), a.asRequest(local).fixedStart);
  }

  @Test
  public void forwardedLabInstructionsSplitAtExplicitDeadline() {
    a.reply("软件工程实验指导书：2026-12-17 21:00 前完成需求分析、系统设计和实验报告。", false, local, now);
    assertEquals("2026-12-17 21:00", a.deadline);
    assertEquals("需求分析\n系统设计\n实验报告", a.steps);
    say("明天下午两点到五点都可以");
    say("一小时三十分钟");
    StudyPlanner.Request r = a.asRequest(local);
    assertEquals(90, r.duration);
    assertEquals(3, r.steps.size());
    assertEquals(at(14, 0), r.window.start);
  }

  @Test
  public void noGuessForMissingYearOrMorningOrEvening() {
    for (String text :
        Arrays.asList("12月18日 12:00 上课一小时", "明天七点复习高数一小时", "周末跑步半小时", "2027-02-29 12:00 上课一小时")) {
      StudyAgent agent = new StudyAgent();
      agent.reply(text, true, local, now);
      assertTrue(text, agent.start.isEmpty() && agent.from.isEmpty());
    }
  }

  @Test
  public void committedStudyBlocksAvoidCoursesTasksAndCommute() {
    local.fixed.add(new Fixed("课程", new Window(at(14, 0), at(14, 30))));
    Task t = new Task("t", "论文", at(18, 0), 30);
    t.blocks.add(new Window(at(15, 0), at(15, 30)));
    local.tasks.add(t);
    local.events.add(new Event("e", "会议", "", at(16, 20), at(16, 30), 15, 5));
    StudyPlanner.Request r = new StudyPlanner.Request();
    r.title = "实验";
    r.steps = Arrays.asList("分析", "设计", "验证");
    r.window = new Window(at(14, 0), at(18, 0));
    r.duration = 60;
    r.deadline = at(17, 30);
    StudyPlanner.Plan p = StudyPlanner.preview(local, r, null, now);
    assertEquals(1, local.events.size());
    List<Event> e = p.entries();
    assertEquals(at(15, 40), e.get(0).start);
    assertEquals(at(16, 40), e.get(1).start);
    assertEquals(at(17, 0), e.get(2).start);
    e.get(2).title = "无效的 UI 修改";
    State next = StudyPlanner.commit(local, p, now);
    assertEquals(4, next.events.size());
    assertEquals(3, next.alarms.size());
    assertEquals(at(15, 35), next.alarms.get(0).at);
    assertEquals("实验 · 验证", next.events.get(3).title);
    assertThrows(IllegalStateException.class, () -> StudyPlanner.commit(next, p, now));
    StudyPlanner.finish(next, e.get(0).id, 1, now);
    assertFalse(Planner.reminderIsCurrent(next, e.get(0).id, 1));
    assertTrue(next.event(e.get(0).id).done);
    assertTrue(Planner.reminderIsCurrent(next, e.get(1).id, 1));
  }

  @Test
  public void noImplicitFreeTimeAndNoPartialWrites() {
    StudyPlanner.Request r = new StudyPlanner.Request();
    r.title = "实验";
    r.duration = 100;
    r.deadline = at(17, 0);
    assertThrows(IllegalArgumentException.class, () -> StudyPlanner.preview(local, r, null, now));
    r.steps = Arrays.asList("分析", "报告");
    r.window = new Window(at(15, 30), at(18, 0));
    Exception failure =
        assertThrows(
            IllegalArgumentException.class, () -> StudyPlanner.preview(local, r, null, now));
    assertTrue(failure.getMessage(), failure.getMessage().contains("10 分钟"));
    assertTrue(local.events.isEmpty());
  }

  @Test
  public void chooseLaterDryIntervalSkipRainAndVerifyAtCommit() {
    say("明晚跑步半小时");
    say("北京");
    RainForecast weather = forecast("[0,1,0,0,0]", "[5,70,10,15,20]", "[0,61,1,2,0]");
    StudyPlanner.Plan p = StudyPlanner.preview(local, a.asRequest(local), weather, now);
    assertEquals(at(20, 0), p.entries().get(0).start);
    assertThrows(IllegalStateException.class, () -> StudyPlanner.commit(local, p, now + 61));
    assertTrue(StudyPlanner.commit(local, p, now).events.get(0).origin.weather);
  }

  @Test
  public void noOutdoorPlanWhenWetUnknownOrRisky() {
    say("明晚跑步半小时");
    say("北京");
    StudyPlanner.Request r = a.asRequest(local);
    for (RainForecast f :
        Arrays.asList(
            null,
            forecast("[0,0,0,0,0]", "[50,80,70,90,100]", "[0,0,0,0,0]"),
            forecast("[0,0,0,0,0]", "[10,10,10,10,10]", "[95,95,95,95,95]"),
            forecast("[0,null,0,null,0]", "[10,10,10,10,10]", "[0,0,0,0,0]"))) {
      assertThrows(IllegalArgumentException.class, () -> StudyPlanner.preview(local, r, f, now));
    }
    assertTrue(local.alarms.isEmpty());
  }

  private RainForecast forecast(String rain, String prob, String code) {
    JsonObject json =
        JsonParser.parseString(
                "{\"utc_offset_seconds\":28800,\"hourly\":{\"time\":[\"2026-12-17T18:00\",\"2026-12-17T19:00\",\"2026-12-17T20:00\",\"2026-12-17T21:00\",\"2026-12-17T22:00\"],\"precipitation\":"
                    + rain
                    + ",\"precipitation_probability\":"
                    + prob
                    + ",\"weather_code\":"
                    + code
                    + "}}")
            .getAsJsonObject();
    return RainForecast.read(json, "北京", 39.90, 116.4, now);
  }

  @Test
  public void singleFixedClassCannotOverwriteLockedPeriod() {
    local.fixed.add(new Fixed("高数", new Window(at(15, 0), at(16, 0))));
    say("明天下午三点开会半小时");
    Exception error =
        assertThrows(
            IllegalArgumentException.class,
            () -> StudyPlanner.preview(local, a.asRequest(local), null, now));
    assertTrue(error.getMessage(), error.getMessage().contains("高数"));
  }

  @Test
  public void invalidOrStaleModelFieldsDoNotMutateDraft() {
    String source = "实训内容包括需求分析、系统设计，2026-12-17 21:00 前完成。";
    assertThrows(
        IllegalArgumentException.class,
        () -> StudyProposal.apply(a, "{\"title\":\"实训\",\"steps\":[\"系统设计\",\"舞会\"]}", source));
    assertTrue(a.title.isEmpty());
    StudyProposal.apply(
        a,
        "{\"title\":\"实训\",\"steps\":[\"需求分析\",\"系统设计\"],\"deadline\":{\"value\":\"2026-12-17"
            + " 21:00\",\"evidence\":\"2026-12-17 21:00\"},\"tool\":\"write\"}",
        source);
    assertEquals("需求分析\n系统设计", a.steps);
    assertEquals("2026-12-17 21:00", a.deadline);
    assertTrue(local.events.isEmpty());
  }

  @Test
  public void importedCalendarUnderstandsUtcAndRejectsRecurringAndConflicting() {
    String one =
        "BEGIN:VEVENT\r\n"
            + "DTSTART:20261217T010000Z\r\n"
            + "DTEND:20261217T023000Z\r\n"
            + "SUMMARY:密码学\r\n"
            + "END:VEVENT\r\n";
    String calendar =
        "BEGIN:VCALENDAR\r\n"
            + one
            + one
            + one.replace("SUMMARY", "RRULE:FREQ=WEEKLY\r\nSUMMARY")
            + "END:VCALENDAR";
    CourseImport parsed = CourseImport.read(calendar, local, now);
    assertEquals(1, parsed.courses.size());
    assertEquals(2, parsed.skipped);
    assertEquals(at(9, 0), parsed.courses.get(0).window.start);
    parsed.save(local, Collections.singleton(0), "ICS", now);
    assertEquals(1, local.fixed.size());
    assertTrue(CourseImport.read(calendar, local, now).courses.isEmpty());
  }

  @Test
  public void textCourseSelectionOnlyAddsChosenClasses() {
    CourseImport parsed =
        CourseImport.read(
            "高数 2026-12-17 08:00-09:40\n2026年12月17日 15:00 至 16:00 密码学\n每周三 13:00-15:00",
            local,
            now);
    assertEquals(2, parsed.courses.size());
    parsed.save(local, Collections.singleton(1), "课表", now);
    assertEquals("密码学", local.fixed.get(0).title);
  }

  @Test
  public void noRequestedTimeUsesOnlyPreviouslyOfferedSlots() {
    local.availability.add(new Window(at(18, 0), at(18, 50)));
    local.availability.add(new Window(at(21, 0), at(22, 0)));
    say("帮我找时间跑步半小时");
    assertEquals(StudyAgent.Need.CITY, a.need(local));
    say("南京");
    StudyPlanner.Request req = a.asRequest(local);
    req.city = "北京";
    StudyPlanner.Plan p =
        StudyPlanner.preview(
            local, req, forecast("[0,1,0,0,0]", "[10,80,0,0,10]", "[0,61,0,0,0]"), now);
    assertEquals(at(21, 0), p.entries().get(0).start);
  }

  @Test
  public void aFollowUpWithUnclearClockCannotCommitEarlierTime() {
    say("明天 15:00 去上课一小时");
    say("改成七点");
    assertEquals(StudyAgent.Need.WHEN, a.need(local));
    assertTrue(a.start.isEmpty());
  }

  @Test
  public void multiStepPlanKeepsNonRoundedMinutesWhenSlotIsTight() {
    StudyPlanner.Request r = new StudyPlanner.Request();
    r.title = "实验";
    r.duration = 31;
    r.steps = Arrays.asList("一", "二", "三");
    r.window = new Window(at(16, 2), at(16, 33));
    assertEquals(at(16, 33), StudyPlanner.preview(local, r, null, now).entries().get(2).end);
  }

  @Test
  public void competitionNeedsOneMilestoneBeforeSchedulingSubmission() {
    a.reply("创新大赛，报名截止 2026-12-17 18:00；提交截止 2026-12-20 21:00，需演示视频、源代码。", false, local, now);
    assertEquals(StudyAgent.Need.MILESTONE, a.need(local));
    assertEquals(2, a.milestones.size());
    assertThrows(IllegalArgumentException.class, () -> a.asRequest(local));
    a.selectMilestone(1, local, now);
    assertEquals("2026-12-20 21:00", a.deadline);
    assertEquals("演示视频\n源代码", a.steps);
    say("明天下午三点到六点有空");
    say("两小时");
    StudyPlanner.Request r = a.asRequest(local);
    assertEquals("竞赛", r.agent);
    assertEquals(2, StudyPlanner.preview(local, r, null, now).entries().size());
  }

  @Test
  public void socialOptionsCannotOverlapClassOrStartBeforeTravel() {
    local.fixed.add(new Fixed("实验课", new Window(at(18, 0), at(19, 0))));
    say("明晚社团聚餐一小时，步行十五分钟");
    StudyPlanner.Request r = a.asRequest(local);
    List<Window> result = SocialAgent.alternatives(local, r, now);
    assertEquals(2, result.size());
    assertEquals(at(19, 15), result.get(0).start);
    assertEquals(at(20, 30), result.get(1).start);
    assertEquals("社团与生活", r.agent);
    assertTrue(local.events.isEmpty());
  }

  @Test
  public void personalTravelIncludesCommuteAndActualReminder() {
    say("明天 16:00 去北京南站，路程四十分钟，提前二十分钟提醒，停留半小时");
    StudyPlanner.Request r = a.asRequest(local);
    assertEquals("北京南站", r.place);
    assertEquals("出行与运动", r.agent);
    Event e = StudyPlanner.preview(local, r, null, now).entries().get(0);
    assertEquals(at(15, 0), e.reminderAt());
  }
}
