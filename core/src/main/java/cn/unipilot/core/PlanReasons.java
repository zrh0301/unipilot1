package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.Batch;
import java.time.LocalDate;
import java.util.*;

/** Explain only facts derived from this local preview, including actual time and load. */
public final class PlanReasons {
  private PlanReasons() {}

  public static String overload(State state, List<Event> draft, SecretaryProfile p) {
    Map<LocalDate, Integer> extra = ProjectPlanner.projectLoad(draft);
    if (extra.isEmpty()) return "";
    Set<String> replacing = new HashSet<>();
    for (Event e : draft) replacing.add(e.id);
    List<Event> other = new ArrayList<>();
    for (Event e : state.events) if (!replacing.contains(e.id)) other.add(e);
    Map<LocalDate, Integer> prior = ProjectPlanner.projectLoad(other);
    for (Map.Entry<LocalDate, Integer> day : extra.entrySet()) {
      int total = day.getValue() + prior.getOrDefault(day.getKey(), 0);
      if (total > p.dailyMinutes)
        return day.getKey()
            + " 的分日任务合计 "
            + total
            + " 分钟，超过每天目标 "
            + (total - p.dailyMinutes)
            + " 分钟。可以延长截止时间或减少任务量。";
    }
    return "";
  }

  public static String explain(
      State state, Batch batch, List<Event> draft, SecretaryProfile profile) {
    if (draft.isEmpty()) return "只取消你选中的这次安排，确认前保留原日程。";
    Set<String> reasons = new LinkedHashSet<>();
    boolean projects = draft.stream().anyMatch(e -> e.origin != null && e.origin.projectTask);
    if (projects) reasons.add("分日任务按步骤先后安排，多个项目每天合计以 " + profile.dailyMinutes + " 分钟为目标。");
    if (batch.originalEdit() != null) reasons.add("确认后替换原时段，保留同一条日程。");
    if (batch.isRecovery()) reasons.add("从剩余工作量出发，优先找连续空档，只顺延受影响的后续步骤。");
    if (batch.cancellation() != null)
      reasons.add("这份草稿以取消「" + batch.cancellation().title + "」为前提。");
    long finish = 0, deadline = Long.MAX_VALUE;
    for (Event e : draft) {
      finish = Math.max(finish, e.end);
      if (e.origin != null && e.origin.deadline > 0)
        deadline = Math.min(deadline, e.origin.deadline);
      if (e.departure() < e.start)
        reasons.add("「" + e.title + "」另留了 " + (e.start - e.departure()) + " 分钟路程和缓冲。");
      if (e.origin != null && e.origin.weather) reasons.add("户外活动在确认时仍需核对天气。");
    }
    if (deadline != Long.MAX_VALUE) reasons.add("最早截止时间是 " + Time.format(deadline) + "。");
    if (deadline != Long.MAX_VALUE
        && draft.stream()
            .allMatch(e -> e.origin != null && e.origin.deadline == draft.get(0).origin.deadline)
        && finish <= deadline)
      reasons.add(
          "计划完成到截止之间还有 "
              + (deadline - finish) / 60
              + " 小时 "
              + (deadline - finish) % 60
              + " 分钟，含其他日程。");
    if (batch.isShift()) reasons.add("只挪动临时占用时间内还没开始的灵活事项，保留原时长，固定安排不动。");
    else if (!projects && !batch.isRecovery() && batch.originalEdit() == null)
      reasons.add("先排指定时间，再为灵活事项找空档，预留用餐、通勤和任务切换时间。");
    String warning = overload(state, draft, profile);
    if (!warning.isEmpty()) reasons.add(warning);
    reasons.addAll(batch.notes);
    reasons.add("这些是初排依据。手动改动的时间会在保存时重新检查。");
    return String.join("\n\n", reasons);
  }
}
