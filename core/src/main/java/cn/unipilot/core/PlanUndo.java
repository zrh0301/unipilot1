package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/** One committed user operation. Keep current delivery status for all unrelated reminders. */
public final class PlanUndo {
  private PlanUndo() {}

  public static State restore(State before, State current, long now) {
    State restored = before.copy();
    restored.alarms = current.copy().alarms;
    restored.audit = current.copy().audit;
    for (Task old : before.tasks) {
      Task changed = current.task(old.id);
      if (changed == null || changed.blocks.equals(old.blocks)) continue;
      if (started(old.blocks, now) || started(changed.blocks, now))
        throw new IllegalStateException("受影响的工作时段已经开始，请先核对剩余工时");
    }
    for (Event latest : current.events) {
      Event old = restored.event(latest.id);
      if (old != null && old.version == latest.version) continue;
      if (old != null && old.active() && old.reminderAt() < now)
        throw new IllegalStateException("原提醒时间已过，请手动核对");
      for (Alarm a : restored.alarms) if (a.eventId.equals(latest.id)) a.status = "已废止";
      if (old == null) continue;
      old.version = latest.version + 1;
      if (old.active()) restored.alarms.add(new Alarm(old.id, old.version, old.reminderAt()));
    }
    restored.log("撤销上次变更，已恢复受影响的安排", now);
    restored.revision = current.revision + 1;
    return restored;
  }

  private static boolean started(List<Window> windows, long now) {
    for (Window w : windows) if (w.start < now) return true;
    return false;
  }
}
