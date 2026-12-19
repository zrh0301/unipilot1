package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/**
 * Local-only view shared by the planning agents. No private titles or sources go into the model
 * request.
 */
public final class ContextHub {
  private ContextHub() {}

  public static List<Window> busy(State state, String replacing) {
    List<Window> result = new ArrayList<>();
    for (Fixed f : state.fixed) result.add(f.window);
    for (Event e : state.events)
      if (e.active() && !e.id.equals(replacing)) result.add(e.occupied());
    for (Task t : state.tasks) if (!t.completed) result.addAll(t.blocks);
    return Intervals.merge(result);
  }

  public static List<Window> permitted(
      State state, Window specified, long now, long deadline, String replacing) {
    List<Window> windows =
        specified == null ? state.availability : Collections.singletonList(specified);
    return Intervals.subtract(Intervals.clip(windows, now, deadline), busy(state, replacing));
  }

  public static String conflict(State state, Window range, String replacing) {
    for (Fixed f : state.fixed) if (f.window.overlaps(range)) return "锁定事项「" + f.title + "」";
    for (Event e : state.events)
      if (e.active() && !e.id.equals(replacing) && e.occupied().overlaps(range))
        return "「" + e.title + "」及出行时间";
    for (Task t : state.tasks)
      if (!t.completed)
        for (Window w : t.blocks) if (w.overlaps(range)) return "任务「" + t.title + "」";
    return "";
  }
}
