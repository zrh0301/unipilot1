package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;

/** Personal retrospectives count calendar records, never infer attention or actual hours. */
public final class DayReview {
  private DayReview() {}

  private static LocalDate day(long now) {
    return LocalDate.parse(Time.format(now).substring(0, 10));
  }

  public static String summary(State state, long now, boolean week) {
    long from = Time.at(day(now).minusDays(week ? 6 : 0), 0, 0);
    int done = 0, missed = 0, running = 0;
    long minutes = 0;
    Event urgent = null;
    for (Event e : state.events) {
      if (e.cancelled
          || e.origin == null
          || ScheduleRules.course(e)
          || "多人出行".equals(e.origin.source)
          || !e.origin.projectTask && !"秘书对话".equals(e.origin.source)) continue;
      if (e.active()
          && e.origin.deadline > now
          && (urgent == null || e.origin.deadline < urgent.origin.deadline)) urgent = e;
      if (e.start < from || e.start > now) continue;
      if (e.done) {
        done++;
        minutes += e.end - e.start;
      } else if (e.end <= now) missed++;
      else running++;
    }
    StringBuilder s = new StringBuilder(week ? "近七天" : "今天");
    s.append("已标记完成 ").append(done).append(" 项，原计划共 ").append(minutes).append(" 分钟。");
    if (running > 0) s.append("\n进行中 ").append(running).append(" 项。");
    if (missed > 0) s.append("\n有 ").append(missed).append(" 项已到结束时间，还没确认进度。需要时告诉我哪一项还差多久。");
    if (urgent != null)
      s.append("\n接下来留意「")
          .append(urgent.origin.projectTask ? urgent.origin.project : urgent.title)
          .append("」，")
          .append(Time.format(urgent.origin.deadline))
          .append(" 截止。");
    else if (missed == 0 && running == 0) s.append("\n暂时没有临近的任务截止时间。");
    return s.toString();
  }

  /** Return 0 for unrelated turns. Ambiguous requests never pick an arbitrary time. */
  public static long restUntil(String text, long now) {
    String s = text.replaceAll("\\s+", "").replaceFirst("[吧。！!]+$", "");
    if (s.matches(
        "(?:今天|今晚)(?:剩下的|剩余的|剩下的任务|的任务|的安排|剩下的安排)?(?:都|全部)?(?:挪到|改到|推到|放到)明天|今天(?:不想学了|先不学了|想休息|剩下的时间休息)"))
      return Time.at(day(now).plusDays(1), 0, 0);
    Matcher duration =
        Pattern.compile(
                "^(?:我|让我|我想|想|先|我想先)?(?:休息|缓一缓|歇|临时有事)([一二两三四五六七八九十半0-9]{1,3}(?:个半小时|个?小时|分钟))$")
            .matcher(s);
    if (duration.matches()) {
      int minutes = ChineseTime.duration(duration.group(1));
      if (minutes <= 0 || minutes > 1440) throw new IllegalArgumentException("休息多久合适？请告诉我一天以内的时长。");
      return now + minutes;
    }
    Matcher until =
        Pattern.compile(
                "^(?:我|我想|今天)?(?:临时有事|有事|要开会|想休息|休息|忙)到((?:今天|明天)?(?:上午|中午|下午|晚上|早上)?(?:[0-2]?\\d[:：][0-5]\\d|[一二两三四五六七八九十0-9]{1,3}点(?:半)?))(?:[，,]?(?:帮我)?(?:重排|调整一下|重新安排|重新规划))?$")
            .matcher(s);
    if (!until.matches()) return 0;
    ChineseTime.Parsed p = ChineseTime.parse(until.group(1), day(now), day(now), true);
    if (p.uncertain || p.times.size() != 1 || p.times.get(0) <= now)
      throw new IllegalArgumentException("请说一个还没到的明确时间，比如“临时有事到下午四点”。");
    return p.times.get(0);
  }

  private static boolean movable(Event e, long now) {
    return CheckIns.eligible(e)
        && e.departure() > now
        && (e.origin.projectTask || e.origin.scope != null && e.origin.scope.startsWith("允许范围"));
  }

  /**
   * Move only sessions whose departure falls in the interruption. Unaffected successors are fences.
   */
  static List<Event> move(
      State source, SecretaryProfile profile, long until, long now, List<String> notes) {
    long tomorrow = Time.at(day(now).plusDays(1), 0, 0);
    if (until <= now || until >= tomorrow + 1440)
      throw new IllegalArgumentException("请指定今天或明天的结束时间。");
    State work = source.copy();
    List<Event> moving = new ArrayList<>();
    int fixed = 0;
    for (Event e : source.events) {
      if (!e.active() || e.departure() >= until || e.end <= now) continue;
      if (movable(e, now)) moving.add(e);
      else fixed++;
    }
    for (Fixed f : source.fixed) if (f.window.start < until && f.window.end > now) fixed++;
    for (Task task : source.tasks)
      if (!task.completed) for (Window w : task.blocks) if (w.start < until && w.end > now) fixed++;
    String kept = fixed == 0 ? "" : "这段时间还有 " + fixed + " 项固定、已开始或不适合自动移动的安排，请留意。";
    if (moving.isEmpty()) throw new IllegalArgumentException("这段时间没有能往后挪的灵活任务。" + kept);
    if (!kept.isEmpty()) notes.add(kept);
    moving.sort(Comparator.comparingLong(e -> e.start));
    for (Event e : moving) work.events.remove(work.event(e.id));
    List<Event> proposed = new ArrayList<>();
    for (Event e : moving) {
      long end = tomorrow + 1440;
      if (e.origin.deadline > 0) end = Math.min(end, e.origin.deadline);
      for (Event other : source.events)
        if (e.origin.projectTask
            && other.active()
            && other.origin != null
            && Objects.equals(e.origin.group, other.origin.group)
            && other.departure() >= until
            && other.start > e.start) end = Math.min(end, other.departure());
      long travel = e.start - e.departure(), length = e.end - e.start;
      long after = until;
      for (Event prior : proposed)
        if (e.origin.projectTask && Objects.equals(e.origin.group, prior.origin.group))
          after = Math.max(after, prior.end);
      after =
          Math.max(
              after,
              now + e.origin.lead + 1 - (Boolean.TRUE.equals(e.origin.beforeStart) ? travel : 0));
      Event revised = null;
      List<Window> available =
          ScheduleRules.free(work, ProjectPlanner.studyWindows(work, after, end, profile), e);
      Map<LocalDate, Integer> load = ProjectPlanner.projectLoad(work.events);
      for (Window w : available) {
        if (w.minutes() < length + travel) continue;
        Event option = e.copy();
        option.start = w.start + travel;
        option.end = option.start + length;
        if (revised == null) revised = option;
        if (!e.origin.projectTask
            || load.getOrDefault(day(option.start), 0) + length <= profile.dailyMinutes) {
          revised = option;
          break;
        }
      }
      if (revised == null)
        throw new IllegalArgumentException(
            "到明天结束前，「" + e.title + "」没有满足截止时间、前后顺序和作息的连续空档。原日程全部保留。");
      work.events.add(revised);
      proposed.add(revised);
    }
    return proposed;
  }

  static State commit(State current, List<Event> proposed, long now) {
    State work = current.copy();
    for (Event e : proposed) {
      Event before = work.event(e.id);
      if (before == null
          || !movable(before, now)
          || before.version != e.version
          || e.departure() <= now) throw new IllegalStateException("有安排已经开始或发生变化，请重新核对。");
      work.events.remove(before);
    }
    for (Event e : proposed) {
      work.events.add(current.event(e.id).copy());
      work = ScheduleEdits.update(work, e, Collections.emptyMap(), now);
    }
    work.revision = current.revision + 1;
    work.log("调整 " + proposed.size() + " 项灵活安排", now);
    return work;
  }
}
