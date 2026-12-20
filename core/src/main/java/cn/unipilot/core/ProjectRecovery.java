package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/** Replace the unfinished session in its own project, moving only successors it displaces. */
final class ProjectRecovery {
  final List<Event> proposed = new ArrayList<>();
  private final Set<String> replaced = new HashSet<>();
  private final long earliest;
  private long nextStart = Long.MAX_VALUE;
  final String summary;
  private final SecretaryProfile profile;

  ProjectRecovery(
      State state, String id, int remaining, long from, long now, SecretaryProfile profile) {
    this.profile = profile;
    Event old = state.event(id);
    if (old == null
        || !old.active()
        || old.origin == null
        || !CheckIns.eligible(old)
        || (!old.origin.projectTask && old.end > now)
        || old.start > now
        || old.origin.group == null
        || old.origin.group.isEmpty()) throw new IllegalArgumentException("这一步已变化或还没开始，请到任务页重新选择。");
    if (remaining <= 0 || remaining > 10080) throw new IllegalArgumentException("请确认这一步还需要多少分钟。");
    if ((old.origin.projectTask || old.origin.deadline > 0) && old.origin.deadline <= now)
      throw new IllegalArgumentException("这一步已经截止，请先核对截止时间。");
    earliest = Math.max(from, old.end);
    State work = state.copy();
    List<Event> chain = new ArrayList<>();
    chain.add(old);
    for (Event e : state.events)
      if (e.active()
          && e.start > now
          && e.origin != null
          && old.origin.projectTask
          && e.origin.projectTask
          && old.origin.group.equals(e.origin.group)) chain.add(e);
    chain.sort(Comparator.comparingLong(e -> e.start));
    for (Event e : chain) work.events.remove(work.event(e.id));

    // Prefer uninterrupted sessions. Use smaller gaps only if the ordered plan would miss a
    // deadline.
    if (!place(work, chain, remaining, now, false)) {
      proposed.clear();
      replaced.clear();
      if (!place(work, chain, remaining, now, true))
        throw new IllegalArgumentException("截止前的空档放不下剩余内容和后续步骤，原计划已保留。请核对剩余用时或可用时段。");
    }
    Event first = proposed.get(0);
    summary =
        "「"
            + old.title
            + "」还需 "
            + remaining
            + " 分钟，建议 "
            + Time.format(first.start)
            + " 继续。"
            + (replaced.size() > 1 ? "为保持顺序，需顺延同一任务的 " + (replaced.size() - 1) + " 个后续时段。" : "")
            + (proposed.size() > replaced.size() ? "连续空档不足，已分段安排。" : "")
            + "确认后更新原安排和提醒。";
  }

  /** Prefer the user's usual time on the earliest feasible day, without moving a successor. */
  private List<Window> preferTime(List<Window> slots, Event e, long need, int travel) {
    if (profile.preferred(e.title).isEmpty()) return slots;
    java.time.LocalDate first = null;
    for (Window gap : slots) {
      if (gap.minutes() < need + travel) continue;
      java.time.LocalDate date = java.time.LocalDate.parse(Time.format(gap.start).substring(0, 10));
      if (first != null && !date.equals(first)) break;
      first = date;
      Window preferred =
          profile.preferredWindow(date, e.title, new Window(gap.start + travel, gap.end));
      if (preferred != null && preferred.minutes() >= need)
        return Collections.singletonList(new Window(preferred.start - travel, preferred.end));
    }
    return slots;
  }

  private boolean place(State work, List<Event> chain, int remaining, long now, boolean split) {
    long cursor = earliest;
    for (Event e : chain) {
      if (e != chain.get(0) && e.departure() >= cursor) {
        nextStart = e.departure();
        break;
      }
      long need = e == chain.get(0) ? remaining : e.end - e.start;
      int travel = e.travelMinutes + e.bufferMinutes;
      int notice = e.origin.lead - (Boolean.TRUE.equals(e.origin.beforeStart) ? travel : 0);
      long from = Math.max(cursor, now + Math.max(0, notice) + 1);
      List<Window> windows =
          ProjectPlanner.studyWindows(
              work, from, e.origin.deadline > 0 ? e.origin.deadline : now + 7 * 1440, profile);
      boolean first = true;
      List<Window> slots = ScheduleRules.free(work, windows, e);
      if (!split && chain.size() == 1) slots = preferTime(slots, e, need, travel);
      for (Window free : slots) {
        long capacity = free.minutes() - travel;
        if (capacity <= 0 || (!split && capacity < need)) continue;
        Event part = e.copy();
        if (first) {
          replaced.add(e.id);
          part.version++;
          first = false;
        } else {
          part.id = UUID.randomUUID().toString();
          part.version = 1;
          if (part.title.length() <= 197 && !part.title.endsWith("（续）")) part.title += "（续）";
        }
        part.start = free.start + travel;
        long length = Math.min(need, capacity);
        part.end = cursor = part.start + length;
        proposed.add(part);
        need -= length;
        if (need == 0) break;
      }
      if (need != 0) return false;
    }
    return true;
  }

  State commit(State current, long revision, List<Event> edited, long now) {
    if (current.revision != revision) throw new IllegalStateException("日程已有变化，请重新规划后确认。");
    State work = current.copy();
    work.events.removeIf(e -> replaced.contains(e.id));
    for (Alarm a : work.alarms) if (replaced.contains(a.eventId)) a.status = "已废止";
    State next =
        ScheduleEdits.confirm(work, revision, proposed, edited, Collections.emptyMap(), now);
    long cursor = earliest;
    for (Event plan : proposed) {
      Event e = next.event(plan.id);
      if (e.departure() < cursor
          || e.end > nextStart
          || plan.origin.deadline > 0 && e.end > plan.origin.deadline)
        throw new IllegalArgumentException("请保持子任务的先后顺序，并在原截止时间前完成。");
      if (ProjectPlanner.studyWindows(work, e.departure(), e.end, profile).stream()
          .noneMatch(w -> w.start <= e.departure() && w.end >= e.end))
        throw new IllegalArgumentException("补排时间需要在可用时段内。");
      cursor = e.end;
    }
    next.log("补排「" + proposed.get(0).title + "」，更新 " + proposed.size() + " 个时段", now);
    return next;
  }
}
