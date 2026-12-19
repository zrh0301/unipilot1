package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;

/** Shared local constraints for automatic planning, review and manual rescheduling. */
public final class ScheduleRules {
  public static final int TRANSITION = 10;

  private ScheduleRules() {}

  public static boolean course(Event event) {
    return event != null
        && event.origin != null
        && ("AI课表导入".equals(event.origin.source) || "课程".equals(event.origin.agent));
  }

  private static boolean sameTask(Event a, Event b) {
    return a != null
        && b != null
        && !course(a)
        && !course(b)
        && a.origin != null
        && b.origin != null
        && a.origin.group != null
        && !a.origin.group.isEmpty()
        && a.origin.group.equals(b.origin.group);
  }

  private static boolean dining(Event event) {
    return event != null
        && event.title != null
        && event.title.matches("(?s).*(午餐|晚餐|午饭|晚饭|聚餐|吃饭|用餐|约饭).*")
        && !event.title.matches("(?s).*(复习|学习|实验|编程|背诵|作业|论文|报告|代码|开会).*");
  }

  private static int travel(Event candidate) {
    return candidate == null ? 0 : candidate.travelMinutes + candidate.bufferMinutes;
  }

  private static Window reserved(Window block, int gap, int arrivingTravel) {
    return new Window(block.start - gap, block.end + Math.max(0, gap - arrivingTravel));
  }

  static Window reserved(Event event, Event candidate) {
    int gap = sameTask(event, candidate) || course(event) && course(candidate) ? 0 : TRANSITION;
    return new Window(
        Math.min(event.departure(), event.start - gap),
        event.end + Math.max(0, gap - travel(candidate)));
  }

  public static List<Window> meals(long from, long until) {
    List<Window> result = new ArrayList<>();
    if (until <= from) return result;
    LocalDate day = LocalDate.parse(Time.format(from).substring(0, 10));
    while (Time.at(day, 0, 0) < until) {
      result.add(new Window(Time.at(day, 12, 0), Time.at(day, 13, 0)));
      result.add(new Window(Time.at(day, 18, 0), Time.at(day, 19, 0)));
      day = day.plusDays(1);
    }
    return Intervals.clip(result, from, until);
  }

  public static List<Window> free(State state, Collection<Window> windows, Event candidate) {
    List<Window> busy = new ArrayList<>();
    for (Fixed f : state.fixed)
      busy.add(reserved(f.window, course(candidate) ? 0 : TRANSITION, travel(candidate)));
    for (Event e : state.events)
      if (e.active() && (candidate == null || !e.id.equals(candidate.id)))
        busy.add(reserved(e, candidate));
    for (Task task : state.tasks)
      if (!task.completed)
        for (Window w : task.blocks) busy.add(reserved(w, TRANSITION, travel(candidate)));
    if (!course(candidate) && !dining(candidate))
      for (Window span : windows) busy.addAll(meals(span.start, span.end));
    return Intervals.subtract(windows, busy);
  }

  public static String conflict(State state, Event candidate) {
    Window occupied = candidate.occupied();
    for (Fixed f : state.fixed)
      if (reserved(f.window, course(candidate) ? 0 : TRANSITION, travel(candidate))
          .overlaps(occupied)) return "锁定事项「" + f.title + "」及前后 " + TRANSITION + " 分钟通勤";
    for (Event e : state.events)
      if (e.active() && !e.id.equals(candidate.id) && reserved(e, candidate).overlaps(occupied))
        return "「" + e.title + "」的活动、出行或任务切换时间";
    for (Task task : state.tasks)
      if (!task.completed)
        for (Window w : task.blocks)
          if (reserved(w, TRANSITION, travel(candidate)).overlaps(occupied))
            return "任务「" + task.title + "」及 " + TRANSITION + " 分钟切换时间";
    if (!course(candidate) && !dining(candidate))
      for (Window meal : meals(occupied.start, occupied.end))
        if (meal.overlaps(occupied))
          return Time.clock(meal.start).compareTo("18:00") >= 0
              ? "晚餐预留时段（18:00–19:00）"
              : "午餐预留时段（12:00–13:00）";
    return "";
  }
}
