package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/** Scheduling is local. The model can propose fields, but never writes the calendar. */
public final class StudyPlanner {
  private StudyPlanner() {}

  public static final class Request {
    public String title = "", place = "", source = "本人输入", city = "", replaceId, inboxId;
    public String agent = "学习", evidence = "";
    public long collected, deadline, fixedStart;
    public int duration, lead = Model.DEFAULT_LEAD, travel;
    public boolean beforeStart;
    public boolean outdoor, refreshWeather, usedModel, useRegistered;
    public Window window;
    public List<String> steps = new ArrayList<>();
  }

  public static final class Plan {
    private final long revision;
    private final List<Event> events = new ArrayList<>();
    private final RainForecast weather;
    private final String inboxId;
    public final String group = UUID.randomUUID().toString();

    private Plan(State state, RainForecast weather, String inboxId) {
      revision = state.revision;
      this.weather = weather;
      this.inboxId = inboxId;
    }

    public List<Event> entries() {
      List<Event> result = new ArrayList<>();
      for (Event e : events) result.add(e.copy());
      return result;
    }

    public String describe() {
      StringBuilder b = new StringBuilder();
      Event first = events.get(0);
      Origin o = first.origin;
      b.append(o.project).append(" · ").append(o.agent).append("\n");
      if (first.version > 1) b.append("更新原活动，旧提醒会撤销。\n");
      if (o.deadline > 0) b.append("截止 ").append(Time.format(o.deadline)).append("\n");
      b.append(o.scope).append("\n已预留用餐、任务切换与课程通勤时间。\n");
      for (Event e : events) {
        b.append("\n")
            .append(e.title)
            .append("\n")
            .append(Time.format(e.start))
            .append(" 至 ")
            .append(Time.format(e.end))
            .append("\n")
            .append(e.location.isEmpty() ? "未指定地点" : e.location);
        if (e.travelMinutes > 0) b.append(" · 路程 ").append(e.travelMinutes).append(" 分钟");
        b.append("\n提醒 ").append(Time.format(e.reminderAt())).append("\n");
        if (e.origin.weather) b.append(e.origin.summary).append("\n");
      }
      if (o.weather) b.append(o.refreshWeather ? "提醒时将用所选城市复查天气。" : "提醒时请自行复查天气。").append("\n");
      b.append("\n来自").append(o.source).append(o.usedModel ? " · 参考了已授权的模型建议" : " · 本机整理");
      return b.toString();
    }
  }

  private static void source(State state, String id) {
    if (id == null) return;
    for (Inbox i : state.inbox) if (i.id.equals(id) && "待处理".equals(i.state)) return;
    throw new IllegalStateException("这条收件已经处理或删除");
  }

  private static void checkRequest(Request r, long now) {
    if (StudyAgent.dependsOnWeather(r.title) && !r.outdoor)
      throw new IllegalArgumentException("户外活动须先核对天气。若在室内，请在事项中注明室内");
    if (r.title.trim().isEmpty() || r.title.length() > 100 || r.place.length() > 160)
      throw new IllegalArgumentException("请核对事项名称和地点");
    if (r.duration < 1
        || r.duration > 1440
        || r.lead < 1
        || r.lead > 180
        || r.travel < 0
        || r.travel > 360)
      throw new IllegalArgumentException("请核对总时长（1–1440 分钟）、提醒提前量（1–180 分钟）和路程（0–360 分钟）");
    if (r.steps.size() > 12 || r.steps.size() > r.duration)
      throw new IllegalArgumentException("可安排 1 至 12 步，每步至少 1 分钟");
    for (String step : r.steps)
      if (step.trim().isEmpty() || step.length() > 90)
        throw new IllegalArgumentException("请精简每个步骤的名称");
    if (r.fixedStart > 0 && !r.steps.isEmpty())
      throw new IllegalArgumentException("固定事项按一个时段安排。拆分作业请改用灵活安排");
    if (r.deadline > 0 && r.deadline <= now) throw new IllegalArgumentException("截止时间已过，请重新核对");
    if (r.fixedStart == 0 && r.window == null && r.deadline == 0 && !r.useRegistered)
      throw new IllegalArgumentException("请指定允许安排的时段或截止时间");
    if (r.replaceId != null && r.steps.size() > 1)
      throw new IllegalArgumentException("改期时一次只能调整一个事项");
  }

  public static Plan preview(State state, Request r, RainForecast weather, long now) {
    source(state, r.inboxId);
    checkRequest(r, now);
    if (r.outdoor && (weather == null || !weather.city.equals(r.city)))
      throw new IllegalArgumentException("请先选择预报城市并查询天气");
    Event prior = r.replaceId == null ? null : state.event(r.replaceId);
    if (r.replaceId != null && (prior == null || !prior.active()))
      throw new IllegalArgumentException("原事项已失效，请重新选择");
    boolean fixed = r.fixedStart > 0;
    long limit =
        r.deadline > 0
            ? r.deadline
            : fixed ? r.fixedStart + r.duration : r.window == null ? now + 7 * 1440 : r.window.end;
    if (fixed && r.fixedStart + r.duration > limit) throw new IllegalArgumentException("安排晚于截止时间");
    Plan plan = new Plan(state, r.outdoor ? weather : null, r.inboxId);
    boolean beforeStart = r.beforeStart || r.lead == Model.DEFAULT_LEAD;
    long earliest = now + Math.max(0, r.lead - (beforeStart ? r.travel : 0)) + 1;
    Event context =
        new Event(r.replaceId == null ? "" : r.replaceId, r.title, r.place, 0, 1, r.travel, 0);
    context.origin = new Origin();
    context.origin.group = prior != null && prior.origin != null ? prior.origin.group : plan.group;
    List<Window> slots;
    if (fixed) {
      Window block = new Window(r.fixedStart - r.travel, r.fixedStart + r.duration);
      if (block.start < earliest) throw new IllegalArgumentException("提醒时间已过，请调整开始时间或提前量");
      context.start = r.fixedStart;
      context.end = r.fixedStart + r.duration;
      String conflict = ScheduleRules.conflict(state, context);
      if (!conflict.isEmpty())
        throw new IllegalArgumentException("与" + conflict + "冲突，请改时间或使用灵活安排");
      slots = Collections.singletonList(block);
    } else {
      if (r.window == null && state.availability.isEmpty())
        throw new IllegalArgumentException("没有登记空闲时段，请先指定这次可以使用的时间");
      long searchLimit = r.outdoor ? Math.min(now + 8 * 1440, limit) : limit;
      slots =
          ScheduleRules.free(
              state,
              Intervals.clip(
                  r.window == null ? state.availability : Collections.singletonList(r.window),
                  earliest,
                  searchLimit),
              context);
      if (r.outdoor
          && slots.isEmpty()
          && ((r.window != null && r.window.start >= searchLimit)
              || (r.window == null && limit > searchLimit)))
        throw new IllegalArgumentException("可用时段不在天气预报范围内，请选择近期日期后重试");
    }
    int count = Math.max(1, r.steps.size());
    long cursor = earliest;
    for (int i = 0; i < count; i++) {
      int length = r.duration / count + (i < r.duration % count ? 1 : 0);
      long pick = -1;
      int best = 101;
      long longest = 0;
      boolean wet = false, missing = false;
      for (Window w : slots) {
        long start = Math.max(cursor, w.start) + r.travel;
        longest = Math.max(longest, w.end - start);
        if (!fixed && count == 1) start = Math.floorDiv(start + 4, 5) * 5;
        if (start + length > w.end && Math.max(cursor, w.start) + r.travel + length <= w.end)
          start = Math.max(cursor, w.start) + r.travel;
        for (long t = start; t + length <= w.end; t += 5) {
          int risk = r.outdoor ? weather.risk(t - r.travel, t + length, now) : 0;
          if (risk < 0) {
            missing = true;
            continue;
          }
          if (!RainForecast.dry(risk)) {
            wet = true;
            continue;
          }
          if (risk < best) {
            pick = t;
            best = risk;
          }
          if (best == 0 || count > 1 || fixed) break;
        }
        if (best == 0 || pick >= 0 && count > 1) break;
      }
      if (pick < 0) {
        if (wet || missing)
          throw new IllegalArgumentException(
              (wet ? "可选时段存在降水或恶劣天气风险。" : "")
                  + (missing ? "部分预报缺失或过期。" : "")
                  + "请换个时间或改为室内运动，日程未改动");
        throw new IllegalArgumentException(
            "第 "
                + (i + 1)
                + " 步需要连续 "
                + length
                + " 分钟，最长空档 "
                + longest
                + " 分钟，至少还差 "
                + (length - longest)
                + " 分钟。请扩大可用时段、拆小步骤或调整截止时间");
      }
      String name = r.steps.isEmpty() ? r.title : r.title + " · " + r.steps.get(i);
      Event e =
          new Event(
              prior == null ? UUID.randomUUID().toString() : prior.id,
              name,
              r.place,
              pick,
              pick + length,
              r.travel,
              0);
      if (prior != null) e.version = prior.version + 1;
      e.evidence = r.evidence;
      Origin o = e.origin = new Origin();
      o.agent = r.agent;
      o.project = r.title;
      o.source = r.source;
      o.group = context.origin.group;
      o.order = i + 1;
      o.total = count;
      o.deadline = r.deadline;
      o.lead = r.lead;
      o.beforeStart = beforeStart;
      o.usedModel = r.usedModel;
      o.collected = r.collected > 0 ? r.collected : now;
      o.scope =
          fixed
              ? "本人指定开始时间"
              : r.window == null
                  ? r.deadline > 0 ? "仅使用截止前已登记的时段" : "仅使用未来七天已登记的时段"
                  : "允许范围 " + r.window;
      if (r.outdoor) {
        o.city = weather.city;
        o.latitude = weather.latitude;
        o.longitude = weather.longitude;
        o.forecastAt = weather.fetched;
        o.weather = true;
        o.refreshWeather = r.refreshWeather;
        o.summary =
            weather.city
                + " · "
                + weather.explain(best)
                + "\nOpen-Meteo · "
                + Time.format(weather.fetched);
      }
      e.validate();
      plan.events.add(e);
      cursor = e.end;
    }
    return plan;
  }

  public static State commit(State db, Plan plan, long now) {
    if (plan.revision != db.revision) throw new IllegalStateException("日程已变化，请重新查看建议");
    source(db, plan.inboxId);
    State s = db.copy();
    for (Event candidate : plan.events) {
      Event e = candidate.copy();
      if (e.reminderAt() <= now) throw new IllegalStateException("已经到了提醒时间，请重新安排");
      if (e.origin.weather && !RainForecast.dry(plan.weather.risk(e.departure(), e.end, now)))
        throw new IllegalStateException("天气预报已过期，请重新查询");
      Event old = s.event(e.id);
      if (e.version > 1 && (old == null || !old.active() || old.version + 1 != e.version))
        throw new IllegalStateException("原活动已变化");
      if (!ScheduleRules.conflict(s, e).isEmpty()) throw new IllegalStateException("安排已有冲突，请重新预览");
      if (old != null) {
        s.events.remove(old);
        for (Alarm a : s.alarms) if (a.eventId.equals(old.id)) a.status = "已废止";
      }
      e.origin.confirmed = now;
      s.events.add(e);
      s.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
    }
    if (plan.inboxId != null)
      for (Inbox i : s.inbox) if (i.id.equals(plan.inboxId)) i.state = "已确认";
    s.log("已确认「" + plan.events.get(0).origin.project + "」共 " + plan.events.size() + " 个时段", now);
    s.revision++;
    return s;
  }

  public static void finish(State state, String eventId, long version, long now) {
    Event e = state.event(eventId);
    if (e == null || e.origin == null || !e.active() || e.version != version)
      throw new IllegalArgumentException("该项已处理，请刷新");
    e.done = true;
    e.version++;
    for (Alarm a : state.alarms) if (a.eventId.equals(e.id)) a.status = "已废止";
    state.log("完成「" + e.title + "」，已撤销对应提醒", now);
  }
}
