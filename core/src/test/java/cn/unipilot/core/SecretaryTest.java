package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class SecretaryTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);
  final long now = Time.at(day, 7, 0);

  long at(int hour, int minute) {
    return Time.at(day, hour, minute);
  }

  Secretary.Item item(String name, int minutes) {
    Secretary.Item i = new Secretary.Item();
    i.title = name;
    i.id = name;
    i.minutes = minutes;
    i.date = day.toString();
    return i;
  }

  @Test
  public void fixedAppointmentsAreReservedBeforeFlexibleWorkRegardlessOfMentionOrder() {
    State original = new State();
    Secretary.Item study = item("复习", 60), meeting = item("组会", 60);
    study.from = Time.format(at(14, 0));
    study.until = Time.format(at(17, 0));
    meeting.start = Time.format(at(14, 0));
    Secretary.Batch p =
        Secretary.preview(
            original, Arrays.asList(study, meeting), null, Collections.emptyMap(), now);
    assertTrue(original.events.isEmpty());
    assertTrue(original.alarms.isEmpty());
    State saved = p.commit(original, now);
    assertEquals(2, saved.events.size());
    assertEquals(2, saved.alarms.size());
    assertEquals(
        at(15, 10),
        saved.events.stream().filter(e -> e.title.equals("复习")).findFirst().get().start);
    assertEquals(at(13, 55), saved.alarms.stream().mapToLong(a -> a.at).min().getAsLong());
  }

  @Test
  public void startReminderIgnoresTravelAndSurvivesSplitAndRecovery() {
    Secretary.Item once = item("组会", 30);
    once.start = Time.format(at(14, 0));
    once.travel = 25;
    Secretary.Item project = item("期末复习", 240);
    project.longTerm = true;
    project.deadline = Time.format(at(20, 0) + 7 * 1440);
    project.travel = 15;
    State source = new State();
    State saved =
        Secretary.preview(source, Arrays.asList(once, project), null, Collections.emptyMap(), now)
            .commit(source, now);
    for (Alarm a : saved.alarms) assertEquals(saved.event(a.eventId).start - 5, a.at);
    Event first = ProjectPlanner.ongoing(saved).get(0).steps.get(0);
    State after = Secretary.resume(saved, first.id, 30, 0, first.end).commit(saved, first.end);
    for (Alarm a : after.alarms)
      if (Planner.reminderIsCurrent(after, a.eventId, a.version))
        assertEquals(after.event(a.eventId).start - 5, a.at);
  }

  @Test
  public void clickedSlotLimitsWholeBatchAndCourseIsPreserved() {
    State original = new State();
    original.fixed.add(new Fixed("私人课程", new Window(at(15, 0), at(16, 0))));
    Secretary.Batch p =
        Secretary.preview(
            original,
            Arrays.asList(item("写报告", 50), item("复习", 45)),
            new Window(at(14, 0), at(17, 0)),
            Collections.emptyMap(),
            now);
    assertEquals(at(14, 0), p.entries().get(0).start);
    assertEquals(at(16, 10), p.entries().get(1).start);
    State saved = p.commit(original, now);
    assertEquals(1, saved.fixed.size());
    assertEquals("私人课程", saved.fixed.get(0).title);
  }

  @Test
  public void impossibleWholeBatchNeverPartiallyChangesCalendar() {
    State s = new State();
    long rev = s.revision;
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Secretary.preview(
                s,
                Arrays.asList(item("甲", 60), item("乙", 60)),
                new Window(at(14, 0), at(15, 0)),
                Collections.emptyMap(),
                now));
    assertEquals(rev, s.revision);
    assertTrue(s.events.isEmpty());
    assertTrue(s.alarms.isEmpty());
  }

  @Test
  public void newCalendarRevisionRequiresNewPreviewAndRepeatCommitFails() {
    State s = new State();
    Secretary.Batch p =
        Secretary.preview(
            s, Collections.singletonList(item("复习", 30)), null, Collections.emptyMap(), now);
    State saved = p.commit(s, now);
    assertThrows(IllegalStateException.class, () -> p.commit(saved, now));
    assertThrows(IllegalStateException.class, () -> p.commit(s, at(8, 0)));
  }

  @Test
  public void weatherAndMissingFieldsRequireActualInformation() {
    Secretary.Item run = item("跑步", 30);
    run.outdoor = true;
    assertTrue(Secretary.missing(Collections.singletonList(run)).contains("城市"));
    run.city = "南京";
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Secretary.preview(
                new State(), Collections.singletonList(run), null, Collections.emptyMap(), now));
    run.minutes = 0;
    assertTrue(Secretary.missing(Collections.singletonList(run)).contains("多长时间"));
  }

  @Test
  public void weatherChecksWholeActivityAndFindsLaterDrySlot() {
    JsonObject json = new JsonObject(), hourly = new JsonObject();
    json.addProperty("utc_offset_seconds", 28800);
    JsonArray times = new JsonArray(),
        rain = new JsonArray(),
        prob = new JsonArray(),
        codes = new JsonArray();
    for (int h = 8; h <= 22; h++) {
      times.add(day + String.format(Locale.ROOT, "T%02d:00", h));
      rain.add(h <= 19 ? 1 : 0);
      prob.add(h <= 19 ? 80 : 5);
      codes.add(h <= 19 ? 61 : 0);
    }
    hourly.add("time", times);
    hourly.add("precipitation", rain);
    hourly.add("precipitation_probability", prob);
    hourly.add("weather_code", codes);
    json.add("hourly", hourly);
    RainForecast f = RainForecast.read(json, "南京市", 32, 118, now);
    Secretary.Item run = item("跑步", 30);
    run.outdoor = true;
    run.city = "南京";
    run.from = Time.format(at(18, 0));
    Secretary.Batch p =
        Secretary.preview(
            new State(),
            Collections.singletonList(run),
            null,
            Collections.singletonMap("南京", f),
            now);
    assertEquals(at(20, 0), p.entries().get(0).start);
    assertTrue(p.entries().get(0).origin.refreshWeather);
  }

  @Test
  public void parserKeepsNullFieldsAndMultipleTasksAsDrafts() {
    Secretary.Reply r =
        Secretary.parse(
            "{\"reply\":\"报告要多久？\",\"intent\":\"chat\",\"tasks\":[{\"id\":\"a\",\"title\":\"复习\",\"minutes\":60,\"start\":null},{\"id\":\"b\",\"title\":\"报告\",\"minutes\":null}],\"assumptions\":[]}");
    assertFalse(r.schedule);
    assertEquals(2, r.items.size());
    assertEquals(0, r.items.get(1).minutes);
    assertFalse(Secretary.missing(r.items).isEmpty());
  }

  @Test
  public void fixedTimeOutsideChosenSlotCannotSilentlyEscape() {
    Secretary.Item i = item("组会", 60);
    i.start = Time.format(at(18, 0));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Secretary.preview(
                new State(),
                Collections.singletonList(i),
                new Window(at(14, 0), at(16, 0)),
                Collections.emptyMap(),
                now));
  }

  @Test
  public void freeSlotsSubtractCoursesTravelAndExistingTaskBlocks() {
    State s = new State();
    s.fixed.add(new Fixed("上课", new Window(at(8, 0), at(10, 0))));
    s.events.add(new Event("meeting", "组会", "西区", at(14, 0), at(15, 0), 20, 10));
    Task t = new Task("t", "写作", at(20, 0), 60);
    t.blocks.add(new Window(at(17, 0), at(18, 0)));
    s.tasks.add(t);
    List<Window> free = Secretary.free(s, day);
    for (Window w : free)
      for (Window busy : ContextHub.busy(s, null)) assertFalse(w.overlaps(busy));
    assertEquals(new Window(at(10, 10), at(12, 0)), free.get(0));
  }
}
