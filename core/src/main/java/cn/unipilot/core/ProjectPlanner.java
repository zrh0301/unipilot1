package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;

/** One calendar entry per work session. Group progress is derived from the same entries. */
public final class ProjectPlanner {
  private ProjectPlanner() {}

  public static boolean isExam(String title) {
    return title != null && title.matches(".*(复习|考试|期末|期中|备考|应试|考研|考前|四六级).*");
  }

  private static LocalDate date(long minute) {
    return LocalDate.parse(Time.format(minute).substring(0, 10));
  }

  public static String priority(long deadline, long now) {
    long left = deadline - now;
    return left <= 0
        ? "已逾期"
        : left <= 1440 ? "紧急" : left <= 3 * 1440 ? "高优先级" : left <= 7 * 1440 ? "中优先级" : "常规";
  }

  public static final class Project {
    public final String title;
    public final List<Event> steps = new ArrayList<>();
    public int done, remaining;
    public long deadline = Long.MAX_VALUE;

    private Project(String title) {
      this.title = title;
    }
  }

  public static List<Project> ongoing(State s) {
    Map<String, Project> groups = new LinkedHashMap<>();
    for (Event event : s.events) {
      Origin o = event.origin;
      if (o == null || !o.projectTask || event.cancelled) continue;
      Project p = groups.computeIfAbsent(o.group, key -> new Project(o.project));
      p.steps.add(event);
      if (event.done) p.done++;
      else {
        p.remaining += event.end - event.start;
        if (o.deadline > 0) p.deadline = Math.min(p.deadline, o.deadline);
      }
    }
    List<Project> result = new ArrayList<>();
    for (Project p : groups.values()) {
      if (p.remaining == 0) continue;
      p.steps.sort(Comparator.comparingLong(e -> e.start));
      result.add(p);
    }
    result.sort(Comparator.comparingLong(p -> p.deadline));
    return result;
  }

  public static final class Todo {
    public final String title;
    public final long start, end;
    public final Event event;

    Todo(String title, long start, long end, Event event) {
      this.title = title;
      this.start = start;
      this.end = end;
      this.event = event;
    }
  }

  public static List<Todo> today(State state, long now) {
    long tomorrow = Time.at(date(now).plusDays(1), 0, 0);
    List<Todo> list = new ArrayList<>();
    for (Event event : state.events)
      if (event.active()) list.add(new Todo(event.title, event.start, event.end, event));
    for (Fixed f : state.fixed) list.add(new Todo(f.title, f.window.start, f.window.end, null));
    for (Task t : state.tasks)
      if (!t.completed) for (Window w : t.blocks) list.add(new Todo(t.title, w.start, w.end, null));
    list.removeIf(t -> t.end <= now || t.start >= tomorrow);
    list.sort(Comparator.comparingLong(t -> t.start));
    return list;
  }

  private static List<String> stages(Secretary.Item i) {
    if (!i.steps.isEmpty()) return i.steps;
    if (i.title.matches(".*(复习|备考|高数|考试|刷题).*"))
      return Arrays.asList("梳理考点与薄弱项", "分专题练习", "限时自测", "错题回顾与查漏补缺");
    if (i.title.matches(".*(实验|开发|编程|代码|系统).*"))
      return Arrays.asList("梳理要求并准备环境", "实现核心功能", "调试与记录结果", "整理报告并检查提交项");
    if (i.title.matches(".*(论文|报告|写作|答辩).*"))
      return Arrays.asList("查阅资料与列提纲", "完成初稿", "补齐论据与图表", "校对定稿");
    return Arrays.asList("明确目标与准备材料", "完成主要内容", "检查与完善");
  }

  private static String period(Secretary.Item item, String text, int first) {
    if (item.stepPeriods != null && first < item.stepPeriods.size()) {
      String explicit = item.stepPeriods.get(first);
      if (explicit != null && explicit.matches("morning|afternoon|evening|any")) return explicit;
    }
    String preferred = item.profile.preferred(item.title);
    if (!preferred.isEmpty())
      return preferred.equals("上午") ? "morning" : preferred.equals("下午") ? "afternoon" : "evening";
    if (text.matches(".*(背诵|记忆|背词|背单词|朗读|默写).*")) return "evening";
    if (text.matches(".*(理解|推导|思考|编写|代码|编程|编码|实现|调试|解题|练习|自测|证明|算法|梳理|分析|设计|错题).*"))
      return "morning";
    if (text.matches(".*(整理|校对|报告|提交|排版).*")) return "afternoon";
    if (item.title.matches(".*(背诵|记忆|单词|背词).*")) return "evening";
    if (item.title.matches(".*(高数|数学|物理|实验|编程|算法).*")) return "morning";
    return "any";
  }

  private static final class Step {
    final String label, period;
    final int minutes;
    Window slot;

    Step(String label, String period, int minutes) {
      this.label = label;
      this.period = period;
      this.minutes = minutes;
    }
  }

  private static List<Step> steps(Secretary.Item i) {
    int target = i.profile.dailyMinutes;
    List<String> labels = stages(i);
    List<Step> result = new ArrayList<>();
    boolean timed =
        i.stepMinutes != null
            && i.stepMinutes.size() == i.steps.size()
            && i.stepMinutes.stream().allMatch(m -> m != null && m > 0)
            && i.stepMinutes.stream().mapToLong(m -> m).sum() == i.minutes;
    // A short topic with no explicit substeps should occupy one uninterrupted slot.
    int count =
        timed
            ? labels.size()
            : Math.max(
                (i.minutes + target - 1) / target,
                i.steps.isEmpty() && i.minutes <= target
                    ? 1
                    : Math.min(labels.size(), Math.max(1, i.minutes / 25)));
    int capacity = target;
    for (int n = 0; n < count; n++) {
      int first = n * labels.size() / count;
      int after = Math.max(first + 1, (n + 1) * labels.size() / count);
      String label = String.join("、", labels.subList(first, after));
      String period = period(i, label, first);
      int minutes =
          timed ? i.stepMinutes.get(n) : (n + 1) * i.minutes / count - n * i.minutes / count;
      // Keep short topics intact. Only a longer chapter can span two study days by design.
      if (capacity < 25 || minutes <= target && minutes > capacity) capacity = target;
      while (minutes > 0) {
        int length = Math.min(minutes, capacity);
        if (minutes > length && minutes - length < 25) length = minutes / 2;
        Step previous = result.isEmpty() ? null : result.get(result.size() - 1);
        if (previous != null
            && previous.label.equals(label)
            && previous.period.equals(period)
            && previous.minutes + length <= target) {
          result.set(result.size() - 1, new Step(label, period, previous.minutes + length));
        } else result.add(new Step(label, period, length));
        minutes -= length;
        capacity = minutes > 0 ? target : capacity - length;
      }
    }
    return result;
  }

  private static Window fitPeriod(
      List<Window> free,
      long from,
      int minutes,
      int travel,
      String period,
      Map<LocalDate, Integer> load,
      int limit) {
    for (Window window : free) {
      long start = Math.max(window.start, from) + travel;
      long end = window.end;
      if (start + minutes > end || load.getOrDefault(date(start), 0) + minutes > limit) continue;
      if (!"any".equals(period)) {
        LocalDate day = date(window.start);
        int hour = "morning".equals(period) ? 8 : "afternoon".equals(period) ? 14 : 19;
        int endHour = "morning".equals(period) ? 12 : "afternoon".equals(period) ? 18 : 22;
        start = Math.max(start, Time.at(day, hour, 0));
        end = Math.min(end, Time.at(day, endHour, 0));
      }
      if (start + minutes <= end) return new Window(start, start + minutes);
    }
    return null;
  }

  private static boolean fitWhole(
      List<Step> work,
      List<Window> free,
      int travel,
      int dailyLimit,
      boolean preferPeriods,
      Map<LocalDate, Integer> existing) {
    Map<LocalDate, Integer> load = new HashMap<>(existing);
    long from = Long.MIN_VALUE;
    for (Step step : work) {
      Window slot =
          preferPeriods && !"any".equals(step.period)
              ? fitPeriod(free, from, step.minutes, travel, step.period, load, dailyLimit)
              : null;
      if (slot == null) slot = fitPeriod(free, from, step.minutes, travel, "any", load, dailyLimit);
      if (slot == null) return false;
      step.slot = slot;
      from = slot.end;
      load.merge(date(slot.start), step.minutes, Integer::sum);
    }
    return true;
  }

  // If no sequence of whole steps fits, consume smaller gaps in the original topic order.
  private static List<Step> fragments(
      List<Step> work,
      List<Window> free,
      Secretary.Item item,
      int dailyLimit,
      Map<LocalDate, Integer> existing) {
    List<Step> result = new ArrayList<>();
    int index = 0, need = item.minutes, remaining = work.get(0).minutes;
    long tomorrow = Long.MIN_VALUE;
    int used = 0;
    for (Window gap : free) {
      if (gap.start >= tomorrow) {
        tomorrow = Time.at(date(gap.start).plusDays(1), 0, 0);
        used = existing.getOrDefault(date(gap.start), 0);
      }
      long start = gap.start + item.travel;
      while (start < gap.end && used < dailyLimit) {
        int length = Math.min(remaining, Math.min((int) (gap.end - start), dailyLimit - used));
        Step original = work.get(index);
        Step part = new Step(original.label, original.period, length);
        part.slot = new Window(start, start + length);
        result.add(part);
        need -= length;
        if (need == 0) return result;
        start = part.slot.end + item.travel;
        used += length;
        remaining -= length;
        if (remaining == 0) remaining = work.get(++index).minutes;
      }
    }
    if (dailyLimit != Integer.MAX_VALUE) return null;
    throw new IllegalArgumentException(
        "「" + item.title + "」截止前还缺 " + need + " 分钟（已预留用餐、任务切换和课程通勤），请调整截止时间、可用时段或剩余用时。");
  }

  static Map<LocalDate, Integer> projectLoad(Collection<Event> events) {
    Map<LocalDate, Integer> result = new TreeMap<>();
    for (Event e : events)
      if (!e.cancelled && e.origin != null && e.origin.projectTask) {
        long from = e.start;
        while (from < e.end) {
          LocalDate day = date(from);
          long until = Math.min(e.end, Time.at(day.plusDays(1), 0, 0));
          result.merge(day, (int) (until - from), Integer::sum);
          from = until;
        }
      }
    return result;
  }

  private static List<Step> arrange(
      State state, Secretary.Item item, List<Window> free, long deadline) {
    List<Step> work = steps(item);
    Map<LocalDate, Integer> existing = projectLoad(state.events);
    List<List<Window>> horizons = new ArrayList<>();
    if ((item.exam || isExam(item.title)) && item.profile.examBufferHours > 0)
      horizons.add(
          Intervals.clip(free, Long.MIN_VALUE, deadline - item.profile.examBufferHours * 60L));
    horizons.add(free);
    for (int limit : new int[] {item.profile.dailyMinutes, Integer.MAX_VALUE}) {
      for (List<Window> slots : horizons) {
        if (fitWhole(work, slots, item.travel, limit, true, existing)
            || fitWhole(work, slots, item.travel, limit, false, existing)) return work;
      }
      if (limit != Integer.MAX_VALUE)
        for (List<Window> slots : horizons) {
          List<Step> partial = fragments(work, slots, item, limit, existing);
          if (partial != null && partial.size() <= 120) return partial;
        }
    }
    return fragments(work, free, item, Integer.MAX_VALUE, existing);
  }

  static List<Window> studyWindows(State state, long start, long end) {
    return studyWindows(state, start, end, new SecretaryProfile());
  }

  static List<Window> studyWindows(State state, long start, long end, SecretaryProfile profile) {
    List<Window> days = new ArrayList<>();
    LocalDate first = date(start);
    for (int d = 0; d < 366; d++) {
      LocalDate day = first.plusDays(d);
      long open = Math.max(start, Time.at(day, 0, 0) + profile.first);
      long close = Math.min(end, Time.at(day, 0, 0) + profile.last);
      if (open >= end) break;
      if (close <= open) continue;
      if (state.availability.isEmpty()) days.add(new Window(open, close));
      else days.addAll(Intervals.clip(state.availability, open, close));
    }
    return days;
  }

  static List<Event> split(State state, Secretary.Item i, long now) {
    if (i.title.trim().isEmpty()
        || i.title.length() > 100
        || i.minutes < 1
        || i.minutes > 10080
        || i.lead < 0
        || i.lead > 180
        || i.travel < 0
        || i.travel > 360) throw new IllegalArgumentException("请核对任务名称和预计用时（1 至 10080 分钟）");
    if (i.outdoor || StudyAgent.dependsOnWeather(i.title))
      throw new IllegalArgumentException("户外活动请按单次日程安排，逐次核对天气。");
    if (!i.start.isEmpty()) throw new IllegalArgumentException("分日计划只需截止时间，请把固定开始时间改成最早可用时间。");
    long deadline = Time.parse(i.deadline);
    if (deadline <= now) throw new IllegalArgumentException("「" + i.title + "」截止时间已过，请修改截止时间。");
    long start = now + Math.max(0, i.reminderMinutes() - i.travel) + 1;
    if (!i.date.isEmpty()) start = Math.max(start, Time.at(LocalDate.parse(i.date), 0, 0));
    if (!i.from.isEmpty()) start = Math.max(start, Time.parse(i.from));
    long end = i.until.isEmpty() ? deadline : Math.min(deadline, Time.parse(i.until));
    if (end <= start) throw new IllegalArgumentException("截止前没有可用时段，请调整时间。");
    List<Window> open = studyWindows(state, start, end, i.profile);
    Event context = new Event("", i.title, i.place, 0, 1, i.travel, 0);
    List<Window> free = ScheduleRules.free(state, open, context);
    List<Step> chosen = arrange(state, i, free, deadline);
    if (chosen.size() > 120) throw new IllegalArgumentException("计划超过 120 个时段，请分阶段规划。");
    String group = UUID.randomUUID().toString();
    List<Event> events = new ArrayList<>();
    for (int n = 0; n < chosen.size(); n++) {
      Window w = chosen.get(n).slot;
      String stage = chosen.get(n).label;
      String title = i.title + " · " + (n + 1) + "/" + chosen.size() + " " + stage;
      if (title.length() > 200) throw new IllegalArgumentException("请精简任务或步骤名称");
      Event e =
          new Event(UUID.randomUUID().toString(), title, i.place, w.start, w.end, i.travel, 0);
      Origin o = e.origin = new Origin();
      o.source = i.localPlan ? "任务规划" : "秘书对话";
      o.usedModel = !i.localPlan;
      o.agent = "学习";
      o.group = group;
      o.projectTask = true;
      o.exam = i.exam || isExam(i.title);
      o.project = i.title;
      o.order = n + 1;
      o.total = chosen.size();
      o.deadline = deadline;
      o.lead = i.reminderMinutes();
      o.beforeStart = true;
      o.collected = now;
      o.scope = "截止前分日安排";
      e.validate();
      events.add(e);
    }
    return events;
  }

  public static List<Secretary.Item> parseRows(String input) {
    List<Secretary.Item> items = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    int line = 0;
    for (String raw : input.replace("\ufeff", "").split("\\r?\\n")) {
      line++;
      String row = raw.trim();
      if (row.isEmpty()) continue;
      String[] parts = row.split("[,，\\t]", -1);
      if (items.isEmpty()
          && parts.length == 3
          && parts[0].trim().matches("任务名称|任务|名称")
          && parts[1].contains("截止")) continue;
      Secretary.Item i = new Secretary.Item();
      try {
        if (parts.length != 3) throw new IllegalArgumentException();
        i.title = parts[0].trim();
        i.deadline = parts[1].trim();
        i.minutes = Integer.parseInt(parts[2].trim());
        if (i.title.isEmpty() || i.title.length() > 100 || i.minutes < 1 || i.minutes > 10080)
          throw new IllegalArgumentException();
        Time.parse(i.deadline);
      } catch (RuntimeException ex) {
        throw new IllegalArgumentException(
            "第 " + line + " 行请填写任务名称、截止时间（yyyy-MM-dd HH:mm）和预计分钟，用逗号隔开。");
      }
      if (!seen.add(i.title + "\n" + i.deadline))
        throw new IllegalArgumentException("第 " + line + " 行与前面重复，请核对。");
      if (items.size() >= 12) throw new IllegalArgumentException("每次最多导入 12 项任务，请分批处理。");
      i.longTerm = true;
      i.localPlan = true;
      i.id = "row-" + line;
      items.add(i);
    }
    if (items.isEmpty()) throw new IllegalArgumentException("请至少填写一项任务。");
    return items;
  }
}
