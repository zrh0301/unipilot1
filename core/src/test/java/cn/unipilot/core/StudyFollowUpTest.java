package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import com.google.gson.Gson;
import org.junit.Test;

public class StudyFollowUpTest {
  private final State state = new State();
  private final long now = Time.parse("2027-01-06 11:00");
  private final Event sorting = step("复习数据结构", "排序算法", now - 120);

  private Event step(String project, String title, long start) {
    Event e =
        new Event(
            "id" + state.events.size(), project + " · 1/2 " + title, "", start, start + 120, 0, 0);
    e.origin = new Origin();
    e.origin.projectTask = true;
    e.origin.project = project;
    e.origin.deadline = now + 1440;
    state.events.add(e);
    return e;
  }

  private StudyFollowUp ask(String text) {
    return StudyFollowUp.respond(state, null, text, now);
  }

  private StudyFollowUp reply(StudyFollowUp before, String answer) {
    return StudyFollowUp.respond(state, before, answer, now);
  }

  @Test
  public void identifiesStepAndOnlyTheNeededTime() {
    StudyFollowUp turn = ask("排序算法没学完，还剩40分钟");
    assertFalse(turn.pending);
    assertEquals(40, turn.minutes);
    assertEquals(30, reply(turn, "还剩30min").minutes);
    assertEquals(60, ask("这个时间段没完成，还剩1h").minutes);
    assertEquals(sorting.id, turn.eventId);
    assertEquals(0, turn.from);
    assertEquals(120, ask("完全没做").minutes);
    assertEquals(60, ask("还差一小时").minutes);
    assertEquals(60, ask("还剩一半").minutes);
    assertEquals(now - 120, sorting.start);
    Event math = step("复习高数", "极限", now - 300);
    StudyFollowUp partial = ask("高数只学了半小时");
    assertEquals(math.id, partial.eventId);
    assertEquals(90, partial.minutes);
    assertEquals(20, ask("高数只学了半小时，还剩20分钟").minutes);
  }

  @Test
  public void oneQuestionRetainsTheDayAndSelectionAcrossRestart() {
    StudyFollowUp ask = ask("这个时段没完成任务，明天再补");
    assertTrue(ask.pending);
    assertEquals(sorting.id, ask.eventId);
    assertEquals(0, ask.minutes);
    Gson gson = new Gson();
    StudyFollowUp restored = gson.fromJson(gson.toJson(ask), StudyFollowUp.class);
    StudyFollowUp done = reply(restored, "还剩半小时");
    assertEquals(Time.parse("2027-01-07 00:00"), done.from);
    assertEquals(30, done.minutes);
    assertEquals(sorting.id, done.eventId);
    assertEquals(120, reply(StudyFollowUp.select(sorting), "全部").minutes);
    assertEquals(45, reply(StudyFollowUp.select(sorting), "45").minutes);
    assertFalse(reply(ask, "取消").pending);
  }

  @Test
  public void disambiguatesAndRechecksSelectedSession() {
    Event earlier = step("复习数据结构", "排序算法", now - 1440);
    StudyFollowUp ambiguous = ask("排序算法没学完，还剩40分钟");
    assertTrue(ambiguous.pending);
    assertTrue(ambiguous.message.contains(Time.format(earlier.start)));
    assertTrue(ambiguous.message.contains(Time.format(sorting.start)));
    assertEquals(0, ambiguous.minutes);
    StudyFollowUp selected = reply(ambiguous, "第二个");
    assertEquals(earlier.id, selected.eventId);
    assertEquals(40, selected.minutes);
    StudyFollowUp specific = reply(StudyFollowUp.select(earlier), "还剩半小时，明天再补");
    assertEquals(earlier.id, specific.eventId);
    assertEquals(Time.parse("2027-01-07 00:00"), specific.from);
    assertEquals(30, specific.minutes);
    earlier.done = true;
    assertEquals(0, reply(ambiguous, "第二个").minutes);
    sorting.cancelled = true;
    assertEquals(0, reply(StudyFollowUp.select(sorting), "全部").minutes);
  }

  @Test
  public void doesNotGuessAnotherTaskOrHijackOrdinaryChat() {
    step("高数", "极限", now + 60);
    step("物理", "力学", now - 60).origin.projectTask = false;
    assertEquals(0, ask("高数没做完，还剩半小时").minutes);
    assertEquals(0, ask("物理没做完，还剩半小时").minutes);
    assertEquals(0, ask("我没学完英语，还剩半小时").minutes);
    assertNull(ask("还剩多少时间到期末？"));
    assertNull(ask("离考试还剩30天，预计复习30小时"));
    assertNull(ask("DDL还剩3小时，帮我安排写报告"));
    assertNull(ask("离下课还剩半小时，可以做什么？"));
    assertNull(ask("星期四安排高数半小时"));
    assertNull(ask("全部"));
    assertNull(reply(StudyFollowUp.select(sorting), "明天安排跑步30分钟"));
  }

  @Test
  public void aNamedStepStillWorksWhenTheProjectLabelIsMissing() {
    sorting.origin.project = null;
    assertEquals(0, ask("语文没学完，还剩半小时").minutes);
    assertEquals(40, ask("排序算法没学完，还剩40分钟").minutes);
    assertTrue(ask("这段没完成任务").pending);
  }

  @Test
  public void currentSessionWinsForThisSlot() {
    Event current = step("高数", "极限", now);
    StudyFollowUp progress = ask("这个时段没完成，剩下半小时");
    assertEquals(current.id, progress.eventId);
    assertEquals(30, progress.minutes);
    assertEquals(sorting.id, ask("上一段没学完，还剩20分钟").eventId);
  }
}
