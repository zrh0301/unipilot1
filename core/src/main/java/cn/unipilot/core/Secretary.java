package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.time.LocalDate;
import java.util.*;

/** Conversational proposals are scheduled and checked against the private local calendar. */
public final class Secretary {
  private Secretary() {}

  public static final class Message {
    public String role, text;
    public long at;
    public boolean localOnly;
    public boolean contextBoundary;

    public Message(String role, String text, boolean localOnly) {
      at = Time.now();
      this.role = role;
      this.text = text;
      this.localOnly = localOnly;
    }
  }

  public static final class Memory {
    public transient int tone;
    public List<Message> messages = new ArrayList<>();
    public List<Item> pending = new ArrayList<>();
    public Document document, staged;
    public boolean readingFile, retryFile;
    public StudyFollowUp followUp;
    public List<String> assumptions = new ArrayList<>();
    public long selectedFrom, selectedUntil, lastSavedAt;
    public List<String> lastEventIds = new ArrayList<>();
    public boolean conflict;
    public String input = "";
  }

  public static final class Document {
    public String name, content;
    public boolean once;

    public Document(String name, String content) {
      this.name = name;
      this.content = content;
    }
  }

  public static final class Item {
    public String id = "",
        title = "",
        kind = "学习",
        place = "",
        date = "",
        start = "",
        from = "",
        until = "",
        deadline = "",
        city = "";
    public int minutes, lead = Model.DEFAULT_LEAD, travel;
    public boolean outdoor, longTerm, exam;
    public List<String> steps = new ArrayList<>();
    public List<Integer> stepMinutes = new ArrayList<>();
    public List<String> stepPeriods = new ArrayList<>();
    public boolean localPlan;
    public transient String replaceId;
    public transient SecretaryProfile profile = new SecretaryProfile();
    public boolean leadSpecified;
    // Preserve these fields across local retries and process recreation. They never enter prompts.
    public Set<String> localFields = new HashSet<>();

    public int reminderMinutes() {
      return !leadSpecified && lead == Model.DEFAULT_LEAD ? profile.lead : lead;
    }
  }

  public static final class Reply {
    public String text;
    public boolean schedule, keepSelection = true;
    public List<Item> items = new ArrayList<>();
    public List<String> assumptions = new ArrayList<>();
  }

  private static String string(JsonObject o, String key, String fallback, int max) {
    if (!o.has(key) || o.get(key).isJsonNull()) return fallback;
    String s = o.get(key).getAsString().trim();
    if (s.length() > max) throw new IllegalArgumentException("这次内容有点长，请分几件事告诉我。");
    return s;
  }

  private static int number(JsonObject o, String key, int fallback, int min, int max) {
    if (!o.has(key) || o.get(key).isJsonNull()) return fallback;
    double n = o.get(key).getAsDouble();
    if (!Double.isFinite(n) || n != Math.rint(n) || n < min || n > max)
      throw new IllegalArgumentException("时长或提醒时间还需要核对一下。");
    return (int) n;
  }

  public static Reply parse(String content) {
    if (content == null || content.length() > 30000)
      throw new IllegalArgumentException("这次回复没接完整，请让我再试一次。");
    String json =
        content
            .trim()
            .replaceFirst("^[\\x60]{3}(?:json)?\\s*", "")
            .replaceFirst("\\s*[\\x60]{3}$", "");
    JsonObject data = JsonParser.parseString(json).getAsJsonObject();
    Reply r = new Reply();
    r.text = string(data, "reply", "", 2500);
    r.schedule = "schedule".equals(string(data, "intent", "chat", 30));
    r.keepSelection =
        !data.has("use_selected_time")
            || data.get("use_selected_time").isJsonNull()
            || data.get("use_selected_time").getAsBoolean();
    if (data.has("tasks") && !data.get("tasks").isJsonNull()) {
      if (data.getAsJsonArray("tasks").size() > 12)
        throw new IllegalArgumentException("我们一次先安排十二件以内，其他的接着聊。");
      Set<String> ids = new HashSet<>();
      for (JsonElement element : data.getAsJsonArray("tasks")) {
        JsonObject o = element.getAsJsonObject();
        Item i = new Item();
        i.id = string(o, "id", "task-" + r.items.size(), 80);
        if (!ids.add(i.id)) throw new IllegalArgumentException("有两个任务重复了，请再告诉我一次要安排哪些事。");
        i.title = string(o, "title", "", 100);
        i.kind = string(o, "kind", "学习", 30);
        i.place = string(o, "place", "", 160);
        i.date = string(o, "date", "", 10);
        if (!i.date.isEmpty()) LocalDate.parse(i.date);
        i.start = string(o, "start", "", 16);
        i.from = string(o, "from", "", 16);
        i.until = string(o, "until", "", 16);
        i.deadline = string(o, "deadline", "", 16);
        for (String t : new String[] {i.start, i.from, i.until, i.deadline})
          if (!t.isEmpty()) Time.parse(t);
        i.longTerm =
            o.has("longTerm")
                && !o.get("longTerm").isJsonNull()
                && o.get("longTerm").getAsBoolean();
        if (i.longTerm && o.has("steps") && o.get("steps").isJsonArray()) {
          for (JsonElement part : o.getAsJsonArray("steps")) {
            String step = part.getAsString().trim();
            if (!step.isEmpty() && step.length() <= 70 && i.steps.size() < 12) i.steps.add(step);
          }
        }
        if (i.longTerm && o.has("stepPeriods") && o.get("stepPeriods").isJsonArray()) {
          for (JsonElement part : o.getAsJsonArray("stepPeriods")) {
            if (i.stepPeriods.size() >= 12) break;
            String period = part.isJsonPrimitive() ? part.getAsString() : "";
            i.stepPeriods.add(period.matches("morning|afternoon|evening|any") ? period : "");
          }
        }
        i.minutes = number(o, "minutes", 0, 0, i.longTerm ? 10080 : 1440);
        if (i.longTerm) {
          i.exam = o.has("exam") && o.get("exam").isJsonPrimitive() && o.get("exam").getAsBoolean();
          if (o.has("stepMinutes")
              && o.get("stepMinutes").isJsonArray()
              && o.getAsJsonArray("stepMinutes").size() == i.steps.size()) {
            int sum = 0;
            for (JsonElement part : o.getAsJsonArray("stepMinutes")) {
              if (!part.isJsonPrimitive() || !part.getAsString().matches("[1-9][0-9]{0,4}")) break;
              int length = part.getAsInt();
              sum += length;
              i.stepMinutes.add(length);
            }
            if (sum != i.minutes || i.stepMinutes.size() != i.steps.size()) i.stepMinutes.clear();
          }
        }
        i.leadSpecified = !string(o, "lead", "", 16).isEmpty();
        if (i.leadSpecified) i.lead = number(o, "lead", Model.DEFAULT_LEAD, 1, 180);
        i.travel = number(o, "travel", 0, 0, 360);
        i.city = string(o, "city", "", 40);
        i.outdoor =
            StudyAgent.dependsOnWeather(i.title)
                || o.has("outdoor")
                    && !o.get("outdoor").isJsonNull()
                    && o.get("outdoor").getAsBoolean();
        r.items.add(i);
      }
    }
    if (data.has("assumptions") && !data.get("assumptions").isJsonNull())
      for (JsonElement text : data.getAsJsonArray("assumptions")) {
        String s = text.getAsString();
        if (r.assumptions.size() < 8 && !s.trim().isEmpty())
          r.assumptions.add(s.substring(0, Math.min(160, s.length())));
      }
    if (r.text.isEmpty()) r.text = r.items.isEmpty() ? "我在。你想先安排什么？" : "我来看看这些事怎样放进你的日程。";
    return r;
  }

  public static String missing(List<Item> items) {
    for (Item i : items) {
      if (i.title.isEmpty()) return "你想安排的这件事叫什么？";
      if (i.longTerm && i.deadline.isEmpty()) return "「" + i.title + "」要在什么时候之前完成？请告诉我截止日期和时间。";
      if (i.minutes == 0) return "「" + i.title + "」大约需要多长时间？";
      if (i.outdoor && i.city.isEmpty()) return "安排「" + i.title + "」前，我需要知道你在哪个城市，这样才能避开雨天。";
    }
    return "";
  }

  public static List<Window> free(State state, LocalDate day) {
    return ScheduleRules.free(
        state,
        Collections.singletonList(new Window(Time.at(day, 8, 0), Time.at(day, 22, 0))),
        null);
  }

  public static final class Batch {
    private final List<StudyPlanner.Plan> plans = new ArrayList<>();
    private final List<Event> projects = new ArrayList<>();
    private ProjectRecovery recovery;
    private Event cancellation, originalEdit;
    private final Map<String, Event> moved = new HashMap<>();

    public boolean isShift() {
      return !moved.isEmpty();
    }

    public Event beforeShift(String id) {
      return moved.get(id).copy();
    }

    private final Map<String, String> sourceIds = new HashMap<>();

    public String sourceId(String eventId) {
      return sourceIds.get(eventId);
    }

    public Event originalEdit() {
      return originalEdit == null ? null : originalEdit.copy();
    }

    public Event cancellation() {
      return cancellation == null ? null : cancellation.copy();
    }

    private final long revision;
    private final Map<String, RainForecast> forecasts = new HashMap<>();
    public final List<String> notes = new ArrayList<>();

    private Batch(long revision) {
      this.revision = revision;
    }

    public List<Event> entries() {
      List<Event> result = new ArrayList<>();
      for (StudyPlanner.Plan p : plans) result.addAll(p.entries());
      for (Event e : projects) result.add(e.copy());
      result.sort(Comparator.comparingLong(e -> e.start));
      return result;
    }

    public Map<String, RainForecast> forecasts() {
      return new HashMap<>(forecasts);
    }

    public boolean isRecovery() {
      return recovery != null;
    }

    public State commitReviewed(
        State current, List<Event> edited, Map<String, RainForecast> weather, long now) {
      if (isRecovery()) return recovery.commit(current, revision, edited, now);
      if (current.revision != revision) throw new IllegalStateException("日程已有变化，请重新规划。");
      if (isShift()) {
        if (edited.size() != projects.size()) throw new IllegalArgumentException("这批改动需要一起确认。");
        List<Event> expected = entries();
        for (int n = 0; n < edited.size(); n++) {
          Event a = expected.get(n), b = edited.get(n);
          if (!a.id.equals(b.id)
              || a.start != b.start
              || a.end != b.end
              || !a.title.equals(b.title)) throw new IllegalStateException("改动已变化，请重新核对。");
        }
        return DayReview.commit(current, projects, now);
      }
      if (originalEdit != null) {
        if (edited.size() != 1
            || !originalEdit.id.equals(edited.get(0).id)
            || originalEdit.version != edited.get(0).version
            || originalEdit.end <= now
            || edited.get(0).start <= now) throw new IllegalStateException("改期对象或时间已经变化，请再核对一次。");
        return ScheduleEdits.update(current, edited.get(0), weather, now);
      }
      if (cancellation != null) {
        if (edited.size() != entries().size()) throw new IllegalStateException("请重新核对所有安排。");
        current = without(current, cancellation, now);
        if (edited.isEmpty()) {
          current.revision++;
          return current;
        }
      }
      return ScheduleEdits.confirm(current, revision, entries(), edited, weather, now);
    }

    public State commit(State current, long now) {
      if (current.revision != revision) throw new IllegalStateException("你的日程刚有变化，我需要重新核对一下。");
      if (cancellation != null || !projects.isEmpty())
        return commitReviewed(current, entries(), forecasts, now);
      State next = current;
      for (StudyPlanner.Plan p : plans) next = StudyPlanner.commit(next, p, now);
      return next;
    }
  }

  public static Batch shift(State state, SecretaryProfile profile, long until, long now) {
    Batch plan = new Batch(state.revision);
    plan.projects.addAll(DayReview.move(state, profile, until, now, plan.notes));
    for (Event e : plan.projects) plan.moved.put(e.id, state.event(e.id).copy());
    return plan;
  }

  /** In-place review retains provenance and identity. Approval checks the calendar again. */
  public static Batch previewEdit(State state, Event proposed, long now) {
    Event before = state.event(proposed.id);
    if (before == null
        || !before.active()
        || before.version != proposed.version
        || before.end <= now) throw new IllegalArgumentException("原安排已结束或有变化，请重新选择。");
    if (ScheduleRules.course(before)
        || before.origin != null
            && (before.origin.projectTask || "多人出行".equals(before.origin.source)))
      throw new IllegalArgumentException("课程、分日任务和同行安排请在对应详情里调整。");
    Batch batch = new Batch(state.revision);
    batch.originalEdit = before.copy();
    batch.projects.add(proposed.copy());
    if (proposed.start <= now) throw new IllegalArgumentException("这个时间已经过去了，想改到几点？");
    if (before.origin == null || !before.origin.weather) batch.commit(state, now);
    else {
      String conflict = ScheduleRules.conflict(state, proposed);
      if (!conflict.isEmpty()) throw new IllegalArgumentException("与" + conflict + "冲突，请换个时间。");
    }
    return batch;
  }

  public static Batch resume(State state, String eventId, int minutes, long from, long now) {
    return resume(state, eventId, minutes, from, now, new SecretaryProfile());
  }

  public static Batch resume(
      State state, String eventId, int minutes, long from, long now, SecretaryProfile profile) {
    Batch batch = new Batch(state.revision);
    batch.recovery = new ProjectRecovery(state, eventId, minutes, from, now, profile);
    batch.projects.addAll(batch.recovery.proposed);
    batch.notes.add(batch.recovery.summary);
    return batch;
  }

  // Cancellation can originate only from a locally selected saved event, never from model JSON.
  static State without(State state, Event target, long now) {
    if (target == null) return state;
    State next = state.copy();
    Event old = next.event(target.id);
    if (old == null
        || old.version != target.version
        || !old.active()
        || old.end <= now
        || !old.title.equals(target.title)) throw new IllegalArgumentException("原日程已经变化或结束，请重新核对。");
    if (ScheduleRules.course(old)
        || old.origin != null && (old.origin.projectTask || "多人出行".equals(old.origin.source)))
      throw new IllegalArgumentException("课程、分日任务或同行安排请在对应详情里调整。我保留了原日程。");
    old.cancelled = true;
    old.version++;
    for (Alarm alarm : next.alarms) if (old.id.equals(alarm.eventId)) alarm.status = "已废止";
    next.log("取消「" + old.title + "」", now);
    return next;
  }

  public static Batch previewChange(
      State state,
      Event target,
      List<Item> items,
      Window selected,
      Map<String, RainForecast> weather,
      long now) {
    State proposed = without(state, target, now);
    Batch plan =
        items.isEmpty() && target != null
            ? new Batch(state.revision)
            : preview(proposed, items, selected, weather, now);
    plan.cancellation = target == null ? null : target.copy();
    return plan;
  }

  public static Batch preview(
      State original,
      List<Item> items,
      Window selected,
      Map<String, RainForecast> weather,
      long now) {
    if (items.isEmpty()) throw new IllegalArgumentException("先告诉我你想做什么，我再帮你找时间。");
    String question = missing(items);
    if (!question.isEmpty()) throw new IllegalArgumentException(question);
    List<Item> ordered = new ArrayList<>(items);
    ordered.sort(
        Comparator.comparingInt((Item i) -> i.start.isEmpty() ? 1 : 0)
            .thenComparingLong(
                i -> i.deadline.isEmpty() ? Long.MAX_VALUE : Time.parse(i.deadline)));
    State working = original.copy();
    Batch batch = new Batch(original.revision);
    for (Item i : ordered) {
      if (i.longTerm) {
        if (selected != null) throw new IllegalArgumentException("跨天任务需要多个空档，请先取消选中的时段再规划。");
        List<Event> parts = ProjectPlanner.split(working, i, now);
        batch.projects.addAll(parts);
        working.events.addAll(parts);
        batch.notes.add(
            "「"
                + i.title
                + "」分为 "
                + parts.size()
                + " 步，截止 "
                + i.deadline
                + "。"
                + (working.availability.isEmpty() ? "优先连续完成同一专题，尽早完成计划。" : "只使用你登记的可用时间。"));
        continue;
      }
      StudyPlanner.Request r = new StudyPlanner.Request();
      r.title = i.title;
      r.place = i.place;
      r.duration = i.minutes;
      r.lead = i.reminderMinutes();
      r.beforeStart = true;
      r.travel = i.travel;
      r.agent = i.kind;
      r.outdoor = i.outdoor;
      r.source = "秘书对话";
      r.usedModel = !i.localPlan;
      r.collected = now;
      r.evidence = "由秘书对话生成，经本人确认";
      r.replaceId = i.replaceId;
      LocalDate day =
          !i.date.isEmpty()
              ? LocalDate.parse(i.date)
              : !i.start.isEmpty()
                  ? LocalDate.parse(i.start.substring(0, 10))
                  : selected != null
                      ? LocalDate.parse(Time.format(selected.start).substring(0, 10))
                      : LocalDate.parse(Time.format(now).substring(0, 10));
      if (!i.deadline.isEmpty()) r.deadline = Time.parse(i.deadline);
      if (!i.start.isEmpty()) {
        r.fixedStart = Time.parse(i.start);
        if (selected != null
            && (r.fixedStart - i.travel < selected.start
                || r.fixedStart + i.minutes > selected.end))
          throw new IllegalArgumentException("「" + i.title + "」放不进选中的空档。可以换一段时间，或者告诉我调整时长。");
      } else {
        boolean defaultHours = i.from.isEmpty() && i.until.isEmpty() && selected == null;
        long
            from =
                i.from.isEmpty()
                    ? Time.at(day, 0, 0) + (defaultHours ? i.profile.first : 480)
                    : Time.parse(i.from),
            until =
                i.until.isEmpty()
                    ? Time.at(day, 0, 0) + (defaultHours ? i.profile.last : 1320)
                    : Time.parse(i.until);
        if (selected != null) {
          from = Math.max(from, selected.start);
          until = Math.min(until, selected.end);
        }
        if (until <= from) throw new IllegalArgumentException("这件事与选中的空档不在同一时间。要换个日期吗？");
        r.window = new Window(from, until);
        String range = "灵活事项默认在 " + i.profile.hours() + " 之间找空档。";
        if (defaultHours && !batch.notes.contains(range)) batch.notes.add(range);
      }
      RainForecast forecast = weather.get(i.city);
      if (i.outdoor) {
        if (forecast == null)
          throw new IllegalArgumentException("还没查到" + i.city + "的天气。我们先保留这件事，稍后再选合适的户外时间。");
        r.city = forecast.city;
        r.refreshWeather = true;
      }
      StudyPlanner.Plan p = null;
      if (r.window != null && !i.profile.preferred(i.title).isEmpty()) {
        Window originalWindow = r.window;
        Window preferred = i.profile.preferredWindow(day, i.title, originalWindow);
        if (preferred != null) {
          r.window = preferred;
          try {
            p = StudyPlanner.preview(working, r, forecast, now);
          } catch (IllegalArgumentException unavailable) {
            // The preference is soft. The normal search below still enforces all calendar rules.
          } finally {
            r.window = originalWindow;
          }
        }
        batch.notes.add(
            "「"
                + i.title
                + "」"
                + (p == null
                    ? "偏好的时段排不下，换了一个空档。"
                    : "按你的习惯优先排在" + i.profile.preferred(i.title) + "。"));
      }
      if (p == null) p = StudyPlanner.preview(working, r, forecast, now);
      working = StudyPlanner.commit(working, p, now);
      batch.plans.add(p);
      for (Event e : p.entries()) {
        batch.sourceIds.put(e.id, i.id);
        if (forecast != null) batch.forecasts.put(e.id, forecast);
      }
    }
    return batch;
  }
}
