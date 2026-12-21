package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class ScheduleEditsTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);
  final long now = Time.at(day, 7, 0);

  long at(int h, int m) {
    return Time.at(day, h, m);
  }

  Event event(String id, int h) {
    Event e = new Event(id, id, "图书馆", at(h, 0), at(h + 1, 0), 0, 0);
    e.origin = new Origin();
    e.origin.source = "秘书对话";
    e.origin.group = "original-group";
    e.origin.lead = 10;
    return e;
  }

  State saved(Event e, boolean reminder) {
    State s = new State();
    s.revision = 3;
    s.events.add(e);
    if (reminder) s.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
    return s;
  }

  RainForecast forecast(int rainyHour) {
    JsonObject json = new JsonObject(), hourly = new JsonObject();
    json.addProperty("utc_offset_seconds", 28800);
    JsonArray times = new JsonArray(),
        rain = new JsonArray(),
        prob = new JsonArray(),
        code = new JsonArray();
    for (int h = 0; h < 24; h++) {
      times.add(Time.format(at(h, 0)).replace(' ', 'T'));
      rain.add(h == rainyHour ? 1 : 0);
      prob.add(h == rainyHour ? 90 : 5);
      code.add(h == rainyHour ? 61 : 0);
    }
    hourly.add("time", times);
    hourly.add("precipitation", rain);
    hourly.add("precipitation_probability", prob);
    hourly.add("weather_code", code);
    json.add("hourly", hourly);
    return RainForecast.read(json, "北京", 40, 116, now);
  }

  @Test
  public void confirmUsesEditedFieldsButRetainsProvenanceAndIdentity() {
    State s = new State();
    Event a = event("a", 14), b = event("b", 16);
    Event edit = a.copy();
    edit.title = "复习密码学";
    edit.start = at(19, 30);
    edit.end = at(21, 0);
    edit.origin.deadline = at(21, 0);
    edit.origin.lead = 20;
    edit.origin.group = "forged";
    State result =
        ScheduleEdits.confirm(
            s, 0, Arrays.asList(a, b), Arrays.asList(edit, b), Collections.emptyMap(), now);
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
    Event actual = result.event("a");
    assertEquals("复习密码学", actual.title);
    assertEquals(at(21, 0), actual.end);
    assertEquals(at(21, 0), actual.origin.deadline);
    assertEquals("original-group", actual.origin.group);
    assertEquals(1, result.revision);
    assertEquals(2, result.alarms.size());
    assertEquals(at(19, 10), result.alarms.get(0).at);
  }

  @Test
  public void invalidBatchIsAtomicAndCannotConflictWithCourseOrItself() {
    State s = new State();
    s.fixed.add(new Fixed("课程", new Window(at(18, 0), at(19, 0))));
    Event a = event("a", 14), b = event("b", 16), edit = b.copy();
    edit.start = at(14, 30);
    edit.end = at(15, 30);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s, 0, Arrays.asList(a, b), Arrays.asList(a, edit), Collections.emptyMap(), now));
    edit.start = at(18, 0);
    edit.end = at(19, 0);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s, 0, Arrays.asList(a, b), Arrays.asList(a, edit), Collections.emptyMap(), now));
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
    assertEquals(0, s.revision);
  }

  @Test
  public void reversedTimeDeadlineAndExpiredReminderAreRejected() {
    Event a = event("a", 14), edit = a.copy();
    State s = new State();
    edit.end = edit.start;
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s, 0, Arrays.asList(a), Arrays.asList(edit), Collections.emptyMap(), now));
    edit.end = a.end;
    edit.origin.deadline = at(14, 30);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s, 0, Arrays.asList(a), Arrays.asList(edit), Collections.emptyMap(), now));
    edit.origin.deadline = 0;
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ScheduleEdits.confirm(
                s, 0, Arrays.asList(a), Arrays.asList(edit), Collections.emptyMap(), at(13, 55)));
  }

  @Test
  public void staleConfirmationOrDuplicateIdentityCannotBeSaved() {
    State s = new State();
    s.revision = 1;
    Event a = event("a", 14);
    assertThrows(
        IllegalStateException.class,
        () ->
            ScheduleEdits.confirm(
                s, 0, Arrays.asList(a), Arrays.asList(a), Collections.emptyMap(), now));
    State committed =
        ScheduleEdits.confirm(
            s, 1, Arrays.asList(a), Arrays.asList(a), Collections.emptyMap(), now);
    assertThrows(
        IllegalStateException.class,
        () ->
            ScheduleEdits.confirm(
                committed, 2, Arrays.asList(a), Arrays.asList(a), Collections.emptyMap(), now));
  }

  @Test
  public void updateKeepsIdInvalidatesOldAlarmAndRejectsStaleVersion() {
    Event a = event("a", 14), other = event("other", 20);
    State s = saved(a, true);
    s.events.add(other);
    Event edit = a.copy();
    edit.title = "修改后的报告";
    edit.start = at(16, 0);
    edit.end = at(17, 30);
    edit.origin.lead = 20;
    State result = ScheduleEdits.update(s, edit, Collections.emptyMap(), now);
    assertEquals("a", result.event("a").id);
    assertEquals(2, result.event("a").version);
    assertEquals("已废止", result.alarms.get(0).status);
    assertEquals(at(15, 40), result.alarms.get(1).at);
    assertEquals(2, result.alarms.get(1).version);
    assertFalse(Planner.reminderIsCurrent(result, "a", 1));
    assertTrue(Planner.reminderIsCurrent(result, "a", 2));
    assertEquals(1, result.event("other").version);
    assertEquals(at(20, 0), result.event("other").start);
    assertThrows(
        IllegalStateException.class,
        () -> ScheduleEdits.update(result, edit, Collections.emptyMap(), now));
    assertEquals(1, s.event("a").version);
    assertEquals(1, s.alarms.size());
  }

  @Test
  public void noReminderStaysDisabledAndPastTitleCanBeCorrected() {
    Event a = event("a", 8);
    State s = saved(a, false);
    Event edit = a.copy();
    edit.title = "课程名称订正";
    State result = ScheduleEdits.update(s, edit, Collections.emptyMap(), at(10, 0));
    assertTrue(result.alarms.isEmpty());
    assertEquals("课程名称订正", result.event("a").title);
  }

  @Test
  public void unchangedReminderMustBeRescheduledForNewVersionUnlessAlreadyDelivered() {
    Event a = event("a", 14);
    State s = saved(a, true);
    s.alarms.get(0).status = "已提交系统，触发待验证";
    Event edit = a.copy();
    edit.title = "订正名称";
    State result = ScheduleEdits.update(s, edit, Collections.emptyMap(), now);
    assertEquals("待调度", result.alarms.get(1).status);
    s.alarms.get(0).status = "已触发回调并提交通知，是否看到待确认";
    result = ScheduleEdits.update(s, edit, Collections.emptyMap(), at(14, 1));
    assertEquals("已触发回调并提交通知，是否看到待确认", result.alarms.get(1).status);
  }

  @Test
  public void renameCarriesSnoozeButMovingTheSlotDiscardsIt() {
    Event e = event("snooze", 14);
    State s = saved(e, true);
    Alarm a = s.alarms.get(0);
    a.status = "已提交系统闹钟，触发待验证";
    a.notificationId = -3;
    a.submittedMinute = a.at;
    a.snoozeMillis = a.at * 60000 + 300000;
    Event edit = e.copy();
    edit.title = "改个名字";
    State renamed = ScheduleEdits.update(s, edit, Collections.emptyMap(), now);
    assertEquals(a.snoozeMillis, renamed.alarms.get(1).snoozeMillis);
    assertEquals(0, renamed.alarms.get(1).notificationId);
    assertEquals("待调度", renamed.alarms.get(1).status);
    edit.start += 60;
    edit.end += 60;
    State moved = ScheduleEdits.update(s, edit, Collections.emptyMap(), now);
    assertEquals(0, moved.alarms.get(1).snoozeMillis);
    assertEquals(0, moved.alarms.get(1).submittedMinute);
  }

  @Test
  public void changedOutdoorTimeRequiresDryFreshForecastButRenamingDoesNot() {
    Event a = event("a", 14);
    a.title = "跑步";
    a.origin.weather = true;
    a.origin.city = "北京";
    State s = saved(a, true);
    Event edit = a.copy();
    edit.title = "操场跑步";
    ScheduleEdits.update(s, edit, Collections.emptyMap(), now);
    edit.start = at(16, 0);
    edit.end = at(17, 0);
    assertThrows(
        IllegalArgumentException.class,
        () -> ScheduleEdits.update(s, edit, Collections.emptyMap(), now));
    assertThrows(
        IllegalArgumentException.class,
        () -> ScheduleEdits.update(s, edit, Collections.singletonMap("a", forecast(17)), now));
    State result = ScheduleEdits.update(s, edit, Collections.singletonMap("a", forecast(-1)), now);
    assertEquals(now, result.event("a").origin.forecastAt);
    assertTrue(result.event("a").origin.summary.contains("北京"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ScheduleEdits.update(s, edit, Collections.singletonMap("a", forecast(-1)), now + 61));
  }

  @Test
  public void editedConfirmationReusesWeatherCapturedByBatch() {
    Secretary.Item run = new Secretary.Item();
    run.id = "r";
    run.title = "跑步";
    run.date = day.toString();
    run.minutes = 30;
    run.outdoor = true;
    run.city = "北京";
    run.start = Time.format(at(14, 0));
    State s = new State();
    Secretary.Batch batch =
        Secretary.preview(
            s, Arrays.asList(run), null, Collections.singletonMap("北京", forecast(-1)), now);
    List<Event> edits = batch.entries();
    edits.get(0).title = "操场跑步";
    State result = batch.commitReviewed(s, edits, batch.forecasts(), now);
    assertEquals("操场跑步", result.events.get(0).title);
    assertEquals(1, result.alarms.size());
  }
}
