package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/** Deterministic local planning. No model, network, database or system side effects. */
public final class Planner {
  private Planner() {}

  public static final class Change {
    public final Event proposed;
    public final long baseRevision;
    public final String inboxId;

    public Change(Event e, long r, String i) {
      proposed = e.copy();
      baseRevision = r;
      inboxId = i;
    }
  }

  public static final class TaskPlan {
    public String taskId, title;
    public List<Window> blocks;
    public long missingMinutes, lostMinutes;

    TaskPlan(Task t, List<Window> b, long missing, long lost) {
      taskId = t.id;
      title = t.title;
      blocks = b;
      missingMinutes = missing;
      lostMinutes = lost;
    }

    String fingerprint() {
      return taskId + blocks + "/" + missingMinutes + "/" + lostMinutes;
    }
  }

  public static final class Preview {
    public Change change;
    public Event before, after;
    public List<TaskPlan> tasks = new ArrayList<>();
    public List<String> warnings = new ArrayList<>();
    public boolean replanAllowed = true;

    public String fingerprint() {
      StringBuilder s =
          new StringBuilder(
              after.id
                  + "/"
                  + after.title
                  + "/"
                  + after.evidence
                  + "/"
                  + after.version
                  + "/"
                  + after.start
                  + "/"
                  + after.end
                  + "/"
                  + after.location
                  + "/"
                  + after.travelMinutes
                  + "/"
                  + after.bufferMinutes
                  + "/"
                  + after.reminderAt()
                  + "/"
                  + after.cancelled);
      for (TaskPlan t : tasks) s.append(t.fingerprint());
      return s.append(warnings).toString();
    }
  }

  public static Preview preview(State state, Change change, long now) {
    if (state.revision != change.baseRevision) throw new IllegalStateException("安排已有更新，请重新查看影响");
    Event next = change.proposed.copy();
    next.validate();
    Event before = state.event(next.id);
    if (before == null && next.cancelled) throw new IllegalArgumentException("找不到要取消的活动");
    if (before != null && !before.active()) throw new IllegalArgumentException("请重新选择仍有效的活动");
    if (before != null && before.version != next.version)
      throw new IllegalStateException("活动版本已变化");
    if (change.inboxId != null) {
      Inbox source = null;
      for (Inbox i : state.inbox) if (change.inboxId.equals(i.id)) source = i;
      if (source == null || !"待处理".equals(source.state))
        throw new IllegalStateException("此通知已处理或删除，请查看当前日程");
    }
    if (next.end <= now) throw new IllegalArgumentException("活动已经结束，不创建过期提醒");
    Preview p = new Preview();
    p.change = change;
    p.before = before == null ? null : before.copy();
    p.after = next;
    if (!next.cancelled) {
      if (next.departure() < now)
        p.warnings.add("已晚于最晚出发时间 " + (now - next.departure()) + " 分钟，请自行核对能否到场");
      State locked = state.copy();
      locked.tasks.clear();
      String conflict = ScheduleRules.conflict(locked, next);
      if (!conflict.isEmpty()) p.warnings.add("与" + conflict + "冲突，请选择如何处理");
    }
    if (next.cancelled) return p;
    // Only work blocks hit by the selected occurrence can be changed by this confirmation.
    State working = state.copy();
    working.events.removeIf(e -> e.id.equals(next.id));
    working.events.add(next);
    List<Task> affected = new ArrayList<>();
    for (Task t : state.tasks) {
      if (t.completed) continue;
      boolean hit = false;
      for (Window w : t.blocks)
        if (w.overlaps(ScheduleRules.reserved(next, null)) && Math.min(w.end, next.end) > now)
          hit = true;
      if (hit) affected.add(t);
    }
    affected.sort(Comparator.comparingLong(t -> t.deadline));
    Set<String> ids = new HashSet<>();
    for (Task t : affected) ids.add(t.id);
    working.tasks.removeIf(t -> ids.contains(t.id));
    Map<String, List<Window>> kept = new HashMap<>();
    for (Task t : affected) {
      List<Window> safe =
          ScheduleRules.free(working, Intervals.clip(t.blocks, now, t.deadline), null);
      kept.put(t.id, safe);
      Task reserved = t.copy();
      reserved.blocks = safe;
      working.tasks.add(reserved);
      if (t.blocks.stream().anyMatch(w -> w.start < now)) {
        p.replanAllowed = false;
        p.warnings.add("「" + t.title + "」已有时段开始，请先反馈剩余工时再补排");
      }
    }
    for (Task t : affected) {
      List<Window> safe = kept.get(t.id);
      long loss =
          Intervals.minutes(Intervals.clip(t.blocks, now, t.deadline)) - Intervals.minutes(safe);
      if (!p.replanAllowed) {
        p.tasks.add(new TaskPlan(t, Collections.emptyList(), 0, loss));
        continue;
      }
      working.task(t.id).blocks = new ArrayList<>();
      List<Window> free =
          Intervals.subtract(
              ScheduleRules.free(
                  working, Intervals.clip(state.availability, now, t.deadline), null),
              safe);
      List<Window> blocks = new ArrayList<>(safe);
      long need = Math.max(0, t.remainingMinutes - Intervals.minutes(safe));
      for (Window w : free) {
        if (need == 0) break;
        Window a = new Window(w.start, Math.min(w.end, w.start + need));
        blocks.add(a);
        need -= a.minutes();
      }
      blocks.sort(Comparator.comparingLong(w -> w.start));
      working.task(t.id).blocks = blocks;
      p.tasks.add(new TaskPlan(t, blocks, need, loss));
    }
    if (!affected.isEmpty() && state.availability.isEmpty())
      p.warnings.add("尚未录入可用时段，未登记的时间没有作为空闲使用");
    return p;
  }

  public static State commit(State original, Preview approved, boolean replan, long now) {
    Preview fresh = preview(original, approved.change, now);
    if (!fresh.fingerprint().equals(approved.fingerprint()))
      throw new IllegalStateException("时间或影响已变化，请重新查看影响再确认");
    if (replan && !fresh.replanAllowed) throw new IllegalStateException("请先核对剩余工时");
    State next = original.copy();
    Event e = fresh.after.copy();
    e.version = fresh.before == null ? 1 : fresh.before.version + 1;
    next.events.removeIf(v -> v.id.equals(e.id));
    next.events.add(e);
    if (replan)
      for (TaskPlan t : fresh.tasks) next.task(t.taskId).blocks = new ArrayList<>(t.blocks);
    for (Alarm a : next.alarms) if (a.eventId.equals(e.id)) a.status = "已废止";
    if (e.active()) next.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
    if (approved.change.inboxId != null)
      for (Inbox i : next.inbox) if (i.id.equals(approved.change.inboxId)) i.state = "已确认";
    next.revision++;
    String taskDecision = fresh.tasks.isEmpty() ? "" : replan ? "，已更新工作时段" : "，保留工作冲突";
    next.log((e.cancelled ? "取消" : "保存") + "「" + e.title + "」" + taskDecision, now);
    return next;
  }

  public static TaskPlan progress(State state, String taskId, int remaining, long now) {
    if (remaining < 0 || remaining > 10080)
      throw new IllegalArgumentException("剩余工时须在 0 至 10080 分钟");
    Task t = state.task(taskId);
    if (t == null || t.completed) throw new IllegalArgumentException("找不到未完成任务");
    State working = state.copy();
    working.task(taskId).blocks.clear();
    List<Window>
        safe = ScheduleRules.free(working, Intervals.clip(t.blocks, now, t.deadline), null),
        blocks = new ArrayList<>();
    long need = remaining;
    for (Window w : safe) {
      if (need == 0) break;
      Window keep = new Window(w.start, Math.min(w.end, w.start + need));
      blocks.add(keep);
      need -= keep.minutes();
    }
    for (Window w :
        Intervals.subtract(
            ScheduleRules.free(working, Intervals.clip(state.availability, now, t.deadline), null),
            blocks)) {
      if (need == 0) break;
      Window add = new Window(w.start, Math.min(w.end, w.start + need));
      blocks.add(add);
      need -= add.minutes();
    }
    blocks.sort(Comparator.comparingLong(w -> w.start));
    return new TaskPlan(t, blocks, need, 0);
  }

  public static boolean reminderIsCurrent(State s, String id, long version) {
    Event e = s.reminderEvent(id);
    return e != null && e.active() && e.version == version;
  }
}
