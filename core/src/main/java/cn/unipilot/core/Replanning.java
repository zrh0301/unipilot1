package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import com.google.gson.Gson;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;

/** Local alternatives are proposals only. Every option must pass the full batch checks. */
public final class Replanning {
  private Replanning() {}

  private static final Gson JSON = new Gson();

  public static final class Option {
    public final String label;
    public final List<Item> items;
    public final boolean release;
    public final Batch batch;

    private Option(String label, List<Item> items, boolean release, Batch batch) {
      this.label = label;
      this.items = items;
      this.release = release;
      this.batch = batch;
    }
  }

  static Item copy(Item item) {
    Item copy = JSON.fromJson(JSON.toJson(item), Item.class);
    copy.profile = item.profile;
    return copy;
  }

  private static LocalDate date(long time) {
    return LocalDate.parse(Time.format(time).substring(0, 10));
  }

  private static final String CLOCK =
      "(?:[0-2]?\\d[:：][0-5]\\d|(?:上午|下午|晚上|早上)(?:[0-2]?\\d|[一二两三四五六七八九十]{1,3})点(?:半|一刻|三刻|[0-5]?\\d分)?)";
  private static final String DURATION = "(?:半|[零一二三四五六七八九十两]{1,3}|[0-9]{1,3})(?:个半小时|个?小时|分钟)";

  // Handle only unambiguous corrections to one draft. Questions and compound requests go to chat.
  public static Item adjust(Item item, String message, long now, long proposedStart) {
    if (item.longTerm) return null;
    String value = message.replaceAll("\\s+", "").replaceFirst("[。！!]+$", "");
    Matcher length =
        Pattern.compile("^(改成|改为|缩短到|缩短为|只要|延长到|推迟|延后|提前)(" + DURATION + ")$").matcher(value);
    Matcher clock =
        Pattern.compile("^(?:时间)?(?:改到|改成|改为|换到|换成|推迟到|挪到|提前到)((?:今天|明天|后天)?" + CLOCK + ")(?:开始)?$")
            .matcher(value);
    if (!length.matches() && !clock.matches()) return null;
    Item changed = copy(item);
    long base =
        proposedStart > 0 ? proposedStart : item.start.isEmpty() ? 0 : Time.parse(item.start);
    long start;
    if (length.matches()) {
      int minutes = ChineseTime.duration(length.group(2));
      if (minutes <= 0 || minutes > 1440) return null;
      if (!length.group(1).matches("提前|推迟|延后")) {
        changed.minutes = minutes;
        if (base > 0) changed.start = Time.format(base);
        return changed;
      }
      if (base == 0) return null;
      start = base + (length.group(1).equals("提前") ? -minutes : minutes);
    } else {
      LocalDate previous =
          base > 0 ? date(base) : item.date.isEmpty() ? date(now) : LocalDate.parse(item.date);
      ChineseTime.Parsed parsed = ChineseTime.parse(clock.group(1), date(now), previous, true);
      if (parsed.uncertain || parsed.times.size() != 1) return null;
      start = parsed.times.get(0);
    }
    changed.start = Time.format(start);
    changed.date = date(start).toString();
    changed.from = changed.until = "";
    return changed;
  }

  /** A precise, single, timed request can still be drafted without model credentials. */
  public static Item simple(String message, long now, Window selection) {
    Matcher m =
        Pattern.compile(
                "^(?:请|帮我|请帮我)?(今天|明天|后天)?("
                    + CLOCK
                    + ")(?:开始|安排|去)?([^，,。！？?]{1,36}?)[，,]?(?:大约|大概|约|需要|持续|用时)?("
                    + DURATION
                    + ")[。！!]*$")
            .matcher(message.replaceAll("\\s+", ""));
    if (!m.matches() || m.group(3).matches(".*(删除|取消|提醒|改到|改成|不要|不想|截止|然后|再去|以及|并且).*"))
      return null;
    LocalDate today = date(now);
    ChineseTime.Parsed time =
        ChineseTime.parse(
            (m.group(1) == null ? "" : m.group(1)) + m.group(2),
            today,
            selection == null ? today : date(selection.start),
            true);
    if (time.uncertain || time.times.size() != 1) return null;
    Item item = new Item();
    item.id = "local-task";
    item.localPlan = true;
    item.title = m.group(3);
    item.date = time.day.toString();
    item.start = Time.format(time.times.get(0));
    item.minutes = ChineseTime.duration(m.group(4));
    item.outdoor = StudyAgent.dependsOnWeather(item.title);
    return item.minutes > 0 && item.minutes <= 1440 ? item : null;
  }

  /**
   * Only affirmative, whole commands can select a target. The caller still requires confirmation.
   */
  public static String cancelTitle(String message) {
    Matcher m =
        Pattern.compile(
                "^(?:(?:优先|先)[^，,。！？?]{1,60}[，,。])?(?:请|帮我|请帮我)?(?:删除|删掉|取消|移除)(?:日程中的|日程里的)?[「“]?([^，,。！？?」”]{1,100}?)[」”]?[。！!]*$")
            .matcher(message.replaceAll("\\s+", ""));
    if (!m.matches() || m.group(1).matches(".*(?:吗|么|呢|如何|是否|会不会)$")) return "";
    return m.group(1);
  }

  private static long priorStart(Item item, List<Event> previous) {
    for (Event e : previous)
      if (e.title.equals(item.title) || e.origin != null && item.title.equals(e.origin.project))
        return e.start;
    return 0;
  }

  public static List<Option> options(
      State state,
      List<Item> tasks,
      Window slot,
      Event cancel,
      Map<String, RainForecast> weather,
      long now,
      List<Event> previous,
      Set<Long> skipped) {
    List<Option> out = new ArrayList<>();
    State freeState = Secretary.without(state, cancel, now);
    // The first item can be the user's explicit priority. Move later items first.
    for (int index = tasks.size() - 1; index >= 0 && out.size() < 3; index--) {
      Item item = tasks.get(index);
      long earlier = priorStart(item, previous);
      if (item.longTerm) {
        if (slot == null && earlier == 0) continue;
        Item copy = copy(item);
        if (earlier > 0) copy.from = Time.format(earlier + 30);
        tryOption(out, state, tasks, index, copy, null, cancel, weather, now, slot != null);
        continue;
      }
      long fixed = item.start.isEmpty() ? 0 : Time.parse(item.start);
      LocalDate day =
          fixed > 0
              ? date(fixed)
              : !item.date.isEmpty()
                  ? LocalDate.parse(item.date)
                  : !item.from.isEmpty()
                      ? date(Time.parse(item.from))
                      : slot != null ? date(slot.start) : date(now);
      long begin =
          item.from.isEmpty() ? Time.at(day, 0, 0) + item.profile.first : Time.parse(item.from);
      long end =
          item.until.isEmpty() ? Time.at(day, 0, 0) + item.profile.last : Time.parse(item.until);
      end = Math.min(end, Time.at(day.plusDays(1), 0, 0));
      if (!item.deadline.isEmpty()) end = Math.min(end, Time.parse(item.deadline));
      begin = Math.max(begin, Time.at(day, 0, 0));
      begin = Math.max(begin, now + Math.max(0, item.reminderMinutes() - item.travel) + 1);
      long anchor = earlier > 0 ? earlier : fixed > 0 ? fixed : slot != null ? slot.start : begin;
      if (end <= begin) continue;
      Event candidate = new Event("", item.title, item.place, 0, 1, item.travel, 0);
      // Reserve the other fixed requests too, including their travel and switching time.
      State occupied = freeState;
      for (Item other : tasks) {
        if (other == item || other.longTerm || other.start.isEmpty()) continue;
        if (occupied == freeState) occupied = freeState.copy();
        long t = Time.parse(other.start);
        occupied.events.add(
            new Event(
                "pending-" + occupied.events.size(),
                other.title,
                other.place,
                t,
                t + other.minutes,
                other.travel,
                0));
      }
      List<Window> free =
          ScheduleRules.free(
              occupied, Collections.singletonList(new Window(begin, end)), candidate);
      Set<Long> times = new LinkedHashSet<>();
      // Prefer the exact start of a clicked gap, then later or earlier alternatives that day.
      if (slot != null) {
        times.add(slot.start + item.travel);
        times.add(slot.end - item.minutes);
      }
      for (Window w : free) {
        long first = w.start + item.travel, last = w.end - item.minutes;
        if (first > last) continue;
        if (anchor + 30 >= first && anchor + 30 <= last) times.add(anchor + 30);
        times.add(first);
        times.add(last);
      }
      List<Long> sorted = new ArrayList<>(times);
      sorted.sort(
          Comparator.comparingInt((Long t) -> inside(slot, item, t) ? 0 : 1)
              .thenComparingLong(t -> Math.abs(t - anchor))
              .thenComparingInt(t -> t >= anchor ? 0 : 1));
      for (long t : sorted) {
        if (out.size() >= 3) break;
        if (skipped.contains(t)
            || (t == anchor && (earlier > 0 || fixed > 0))
            || t - item.travel < begin
            || t + item.minutes > end) continue;
        Item copy = copy(item);
        copy.start = Time.format(t);
        boolean release = !inside(slot, item, t);
        tryOption(
            out, state, tasks, index, copy, release ? null : slot, cancel, weather, now, release);
      }
    }
    // Offer the same time tomorrow only as an explicit choice when today is full.
    if (out.isEmpty() && previous.isEmpty() && tasks.size() == 1 && cancel == null) {
      Item item = tasks.get(0);
      if (!item.longTerm
          && !item.start.isEmpty()
          && item.from.isEmpty()
          && item.until.isEmpty()
          && item.deadline.isEmpty()
          && date(Time.parse(item.start)).equals(date(now))) {
        Item tomorrow = copy(item);
        tomorrow.date = date(now).plusDays(1).toString();
        tomorrow.start = tomorrow.date + " " + item.start.substring(11);
        tryOption(out, state, tasks, 0, tomorrow, null, null, weather, now, true);
      }
    }
    return out;
  }

  private static boolean inside(Window w, Item item, long time) {
    return w == null || time - item.travel >= w.start && time + item.minutes <= w.end;
  }

  private static void tryOption(
      List<Option> out,
      State state,
      List<Item> tasks,
      int index,
      Item changed,
      Window slot,
      Event cancel,
      Map<String, RainForecast> weather,
      long now,
      boolean release) {
    List<Item> revised = new ArrayList<>(tasks);
    revised.set(index, changed);
    try {
      Batch batch = Secretary.previewChange(state, cancel, revised, slot, weather, now);
      long t = changed.longTerm ? priorStart(changed, batch.entries()) : Time.parse(changed.start);
      if (t == 0) return;
      String label =
          (release ? (date(t).equals(date(now).plusDays(1)) ? "明天 · " : "换时段 · ") : "")
              + changed.title
              + "  "
              + Time.format(t)
              + (changed.longTerm ? " 开始" : "–" + Time.clock(t + changed.minutes));
      out.add(new Option(label, revised, release, batch));
    } catch (IllegalArgumentException unavailable) {
      // A different item, deadline or a weather constraint can rule out this alternative.
    }
  }
}
