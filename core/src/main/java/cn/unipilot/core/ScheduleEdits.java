package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/** Accept only editable fields, retain identity and provenance, and update reminders atomically. */
public final class ScheduleEdits {
  private ScheduleEdits() {}

  private static Event fields(Event original, Event entered) {
    Event result = original.copy();
    result.title = entered.title == null ? "" : entered.title.trim();
    result.location = entered.location == null ? "" : entered.location.trim();
    result.start = entered.start;
    result.end = entered.end;
    result.travelMinutes = entered.travelMinutes;
    if (result.origin == null) {
      Origin origin = result.origin = new Origin();
      origin.source = "本人录入";
      origin.agent = "日程";
      origin.project = original.title;
      origin.group = original.id;
      origin.total = 1;
      origin.order = 1;
      origin.scope = "本人核对";
    }
    result.origin.lead = entered.origin == null ? 0 : entered.origin.lead;
    result.origin.deadline = entered.origin == null ? 0 : entered.origin.deadline;
    result.validate();
    if (result.location.length() > 160) throw new IllegalArgumentException("地点请控制在 160 字以内");
    if (result.origin.lead < 0 || result.origin.lead > 180)
      throw new IllegalArgumentException("提醒提前量须为 0 至 180 分钟");
    if (result.origin.projectTask && result.origin.deadline <= 0)
      throw new IllegalArgumentException("分日任务需要截止时间");
    if (result.origin.deadline > 0 && result.end > result.origin.deadline)
      throw new IllegalArgumentException("结束时间不能晚于截止时间");
    if (StudyAgent.dependsOnWeather(result.title) && !result.origin.weather)
      throw new IllegalArgumentException("这项户外活动还没有天气信息，请先在对话里补充城市并规划");
    return result;
  }

  public static boolean timeChanged(Event before, Event after) {
    return before.start != after.start
        || before.end != after.end
        || before.travelMinutes != after.travelMinutes;
  }

  private static void weather(Event event, Map<String, RainForecast> forecasts, long now) {
    if (event.origin == null || !event.origin.weather) return;
    RainForecast forecast = forecasts.get(event.id);
    if (forecast == null
        || !forecast.city.equals(event.origin.city)
        || !RainForecast.dry(forecast.risk(event.departure(), event.end, now)))
      throw new IllegalArgumentException("修改后的户外时段没有可用的天气依据，请换一个时间或重新查询天气");
    event.origin.forecastAt = forecast.fetched;
    event.origin.summary =
        forecast.city
            + " · "
            + forecast.explain(forecast.risk(event.departure(), event.end, now))
            + "\nOpen-Meteo · "
            + Time.format(forecast.fetched);
  }

  public static State confirm(
      State current,
      long expected,
      List<Event> proposed,
      List<Event> entered,
      Map<String, RainForecast> forecasts,
      long now) {
    if (current.revision != expected) throw new IllegalStateException("日程已有变化，请重新查看建议后确认");
    if (proposed.size() != entered.size()) throw new IllegalArgumentException("待确认事项已变化，请重新核对");
    Map<String, Event> originals = new LinkedHashMap<>();
    for (Event e : proposed) originals.put(e.id, e);
    Set<String> ids = new HashSet<>();
    State next = current.copy();
    for (Event input : entered) {
      Event original = originals.get(input.id);
      if (original == null || !ids.add(input.id) || current.event(input.id) != null)
        throw new IllegalStateException("这份安排已变化或已经保存，请重新核对");
      Event event = fields(original, input);
      if (event.reminderAt() <= now) throw new IllegalArgumentException("已到这项活动的提醒时间，请调整开始时间或提前量");
      String conflict = ScheduleRules.conflict(next, event);
      if (!conflict.isEmpty())
        throw new IllegalArgumentException("「" + event.title + "」与" + conflict + "冲突，请调整时间");
      weather(event, forecasts, now);
      event.origin.confirmed = now;
      next.events.add(event);
      next.alarms.add(new Alarm(event.id, event.version, event.reminderAt()));
    }
    next.revision = current.revision + 1;
    next.log("核对并保存 " + entered.size() + " 项日程", now);
    return next;
  }

  public static State update(
      State current, Event input, Map<String, RainForecast> forecasts, long now) {
    Event original = current.event(input.id);
    if (original == null || !original.active() || original.version != input.version)
      throw new IllegalStateException("这项日程已经被修改，请关闭后重新打开");
    Event event = fields(original, input);
    if (timeChanged(original, event)) {
      String conflict = ScheduleRules.conflict(current, event);
      if (!conflict.isEmpty()) throw new IllegalArgumentException("与" + conflict + "冲突，请调整开始或结束时间");
      weather(event, forecasts, now);
    }
    Alarm previous = null;
    State next = current.copy();
    for (Alarm alarm : next.alarms)
      if (alarm.eventId.equals(original.id) && alarm.version == original.version) {
        previous = alarm.copy();
        alarm.status = "已废止";
      }
    event.version = original.version + 1;
    event.origin.confirmed = now;
    next.events.removeIf(e -> e.id.equals(event.id));
    next.events.add(event);
    if (previous != null) {
      if (previous.at != event.reminderAt() && event.reminderAt() <= now)
        throw new IllegalArgumentException("已到修改后时段的提醒时间，请调整开始时间或提前量");
      Alarm alarm =
          previous.at == event.reminderAt()
                  && (previous.status.startsWith("已触发")
                      || previous.status.equals("本人确认看到")
                      || previous.submittedMinute > 0
                      || previous.confirmedMinute > 0)
              ? previous
              : new Alarm(event.id, event.version, event.reminderAt());
      alarm.version = event.version;
      alarm.notificationId = 0;
      // A renamed snooze still needs a new PendingIntent for the new event version.
      if (alarm.snoozeMillis > 0) alarm.status = "待调度";
      next.alarms.add(alarm);
    }
    next.revision = current.revision + 1;
    next.log("手动修改「" + event.title + "」", now);
    return next;
  }
}
