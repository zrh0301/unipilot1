package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;

/** Local check-ins are independent of start/departure alarms and never alter task state. */
public final class CheckIns {
  public boolean enabled = true, notify;
  public int quietStart = 22 * 60, quietEnd = 8 * 60;
  private Map<String, Long> dismissed = new HashMap<>(), announced = new HashMap<>();

  private static LocalDate day(long now) {
    return LocalDate.parse(Time.format(now).substring(0, 10));
  }

  public static boolean eligible(Event e) {
    return e != null
        && e.active()
        && e.origin != null
        && !ScheduleRules.course(e)
        && !e.origin.weather
        && !"多人出行".equals(e.origin.source)
        && (e.origin.projectTask || "秘书对话".equals(e.origin.source));
  }

  public static String key(Event e) {
    return e.id + "/" + e.version;
  }

  private long allowed(long time) {
    long midnight = Time.at(day(time), 0, 0);
    int t = (int) (time - midnight);
    if (quietStart > quietEnd && t >= quietStart) return midnight + 1440 + quietEnd;
    if (t < quietEnd && (quietStart > quietEnd || t >= quietStart)) return midnight + quietEnd;
    return time;
  }

  public void dismiss(Event e, long now) {
    prune(now);
    dismissed.put(key(e), now);
  }

  public void announced(Event e, long now) {
    prune(now);
    announced.put(key(e), now);
  }

  private void prune(long now) {
    dismissed.values().removeIf(t -> t < now - 2880);
    announced.values().removeIf(t -> t < now - 2880);
  }

  public static final class Next {
    public final Event event;
    public final long at;

    Next(Event event, long at) {
      this.event = event;
      this.at = at;
    }
  }

  public Next next(State state, long now, boolean background) {
    if (!enabled || background && !notify) return null;
    long floor = now;
    if (background) {
      int today = 0;
      long midnight = Time.at(day(now), 0, 0);
      for (long last : announced.values()) {
        if (last >= midnight) today++;
        floor = Math.max(floor, last + 60);
      }
      if (today >= 3) floor = Math.max(floor, midnight + 1440);
    }
    Next next = null;
    for (Event e : state.events) {
      if (!eligible(e)
          || e.end < now - 720
          || dismissed.containsKey(key(e))
          || background && announced.containsKey(key(e))) continue;
      long at = allowed(Math.max(floor, e.end + 5));
      if (at > e.end + 720) continue;
      if (next == null || at < next.at || at == next.at && e.end > next.event.end)
        next = new Next(e, at);
    }
    return next;
  }

  public Event due(State state, long now) {
    Next n = next(state, now, false);
    return n == null || n.at > now ? null : n.event;
  }

  public static String brief(State state, long now, boolean tomorrow, boolean full) {
    long start = Time.at(day(now).plusDays(tomorrow ? 1 : 0), 0, 0), end = start + 1440;
    List<Event> items = new ArrayList<>();
    Event urgent = null;
    for (Event e : state.events) {
      if (!e.active()) continue;
      if (e.end > Math.max(start, now) && e.start < end) items.add(e);
      if (e.origin != null
          && e.origin.deadline > Math.max(start, now)
          && e.origin.deadline <= end
          && (urgent == null || e.origin.deadline < urgent.origin.deadline)) urgent = e;
    }
    items.sort(Comparator.comparingLong(e -> e.start));
    String label = tomorrow ? "明天" : "今天";
    StringBuilder result = new StringBuilder();
    if (items.isEmpty()) result.append(label).append("没有更多已确认的日程。");
    else {
      result.append(label).append(tomorrow ? "有" : "还有").append(items.size()).append(" 项日程");
      if (!full) result.append("，").append(items.get(0).start <= now ? "正在进行" : "下一项");
      for (Event e : items) {
        result
            .append("\n")
            .append(Time.clock(e.start))
            .append("–")
            .append(Time.clock(e.end))
            .append("  ")
            .append(e.title);
        if (e.departure() < e.start)
          result.append(" · ").append(Time.clock(e.departure())).append(" 出发");
        if (!full) break;
      }
    }
    if (urgent != null)
      result
          .append("\n")
          .append(Time.clock(urgent.origin.deadline))
          .append(" 截止 · ")
          .append(urgent.origin.projectTask ? urgent.origin.project : urgent.title);
    return result.toString();
  }
}
