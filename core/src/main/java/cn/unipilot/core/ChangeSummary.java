package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

public final class ChangeSummary {
  private ChangeSummary() {}

  public static String describe(Planner.Preview p) {
    StringBuilder text = new StringBuilder();
    Event after = p.after;
    if (p.before != null) {
      text.append("原安排\n")
          .append(p.before.title)
          .append(" · ")
          .append(p.before.location)
          .append("\n")
          .append(Time.format(p.before.start))
          .append(" 至 ")
          .append(Time.format(p.before.end))
          .append("\n原出发提醒 ")
          .append(Time.format(p.before.reminderAt()))
          .append("\n\n");
    }
    if (after.cancelled) return text.append("取消这场活动和对应的出发提醒，其他场次不变。").toString();
    text.append(p.before == null ? "新增" : "变更后")
        .append("\n")
        .append(after.title)
        .append(" · ")
        .append(after.location)
        .append("\n")
        .append(Time.format(after.start))
        .append(" 至 ")
        .append(Time.format(after.end))
        .append("\n预计路程 ")
        .append(after.travelMinutes)
        .append(" 分钟，提前 ")
        .append(after.bufferMinutes)
        .append(" 分钟到场")
        .append("\n最晚 ")
        .append(Time.format(after.departure()))
        .append(" 出发");
    for (Planner.TaskPlan t : p.tasks) {
      text.append("\n\n").append(t.title).append(" 被挤占 ").append(t.lostMinutes).append(" 分钟");
      if (p.replanAllowed) {
        for (Window w : t.blocks) text.append("\n").append(w);
        if (t.missingMinutes > 0) text.append("\n已登记时段还差 ").append(t.missingMinutes).append(" 分钟");
      }
    }
    for (String warning : p.warnings) text.append("\n\n").append(warning);
    if (!p.tasks.isEmpty()) text.append("\n\n只更新活动会保留原工作时段和冲突。");
    return text.toString();
  }

  public static String outstanding(Task t, State state, long now) {
    if (t.completed) return "";
    if (t.deadline <= now) return "截止时间已过，请核对进度";
    for (Window w : t.blocks) if (w.start < now) return "已有工作时段开始，请核对剩余工时";
    State working = state.copy();
    working.task(t.id).blocks.clear();
    long assigned =
        Intervals.minutes(
            ScheduleRules.free(working, Intervals.clip(t.blocks, now, t.deadline), null));
    long missing = t.remainingMinutes - assigned;
    return missing > 0 ? "尚有 " + missing + " 分钟未落实到可执行时段" : "";
  }
}
