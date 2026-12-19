package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Model extraction is a proposal. Dates and bell times are confirmed locally before expansion. */
public final class Timetable {
  private Timetable() {}

  public static final class Rule {
    public String title = "", weeks = "", period = "", location = "", start = "", end = "";
    public int weekday;

    public String describe() {
      return "星期" + "一二三四五六日".charAt(weekday - 1) + " · 第" + period + "节 · " + weeks + "周";
    }
  }

  public static final class Bell {
    public String period = "", start = "", end = "";

    public Bell() {}

    public Bell(String period, String start, String end) {
      this.period = period;
      this.start = start;
      this.end = end;
    }
  }

  public static final class Proposal {
    public String semester = "";
    public List<Rule> rules = new ArrayList<>();
    public List<Bell> bells = new ArrayList<>();
    public List<String> warnings = new ArrayList<>();
  }

  private static String text(JsonObject o, String name) {
    return !o.has(name) || o.get(name).isJsonNull() ? "" : o.get(name).getAsString().trim();
  }

  private static String normalized(String s) {
    return s.replaceAll("\\s+", "").replace('–', '-').replace('—', '-').replace('～', '-');
  }

  private static void quoted(String value, String source) {
    if (value.isEmpty() || !normalized(source).contains(normalized(value)))
      throw new IllegalArgumentException("部分课程缺少原文依据，请重新识别或手动核对。");
  }

  public static SortedSet<Integer> weeks(String expression) {
    String raw = expression.trim();
    boolean odd = raw.contains("单"), even = raw.contains("双");
    if (odd && even) throw new IllegalArgumentException("单双周混合规则请拆成两条课程。");
    String value =
        raw.replaceAll("周数[:：]?|周次[:：]?|第|周|单|双|[()（）\\s]", "")
            .replace('，', ',')
            .replace('、', ',')
            .replace('～', '-')
            .replace('—', '-')
            .replace('–', '-')
            .replace("至", "-");
    SortedSet<Integer> result = new TreeSet<>();
    for (String part : value.split(",", -1)) {
      Matcher m = Pattern.compile("^(\\d{1,2})(?:-(\\d{1,2}))?$").matcher(part);
      if (!m.matches()) throw new IllegalArgumentException("请核对周次，例如 1-4,7-9,11-14。");
      int first = Integer.parseInt(m.group(1)),
          last = m.group(2) == null ? first : Integer.parseInt(m.group(2));
      if (first < 1 || last > 52 || last < first)
        throw new IllegalArgumentException("周次须在 1 至 52 之间，范围不能倒序。");
      for (int w = first; w <= last; w++)
        if ((!odd || w % 2 == 1) && (!even || w % 2 == 0)) result.add(w);
    }
    if (result.isEmpty()) throw new IllegalArgumentException("这条规则没有有效周次。");
    return result;
  }

  public static String period(String input) {
    String s = normalized(input).replace("第", "").replace("节", "");
    Matcher m = Pattern.compile("^(\\d{1,2})(?:-(\\d{1,2}))?$").matcher(s);
    if (!m.matches()) throw new IllegalArgumentException("节次请写成 2-4 或 6-8。");
    int a = Integer.parseInt(m.group(1)), b = m.group(2) == null ? a : Integer.parseInt(m.group(2));
    if (a < 1 || b > 30 || b < a) throw new IllegalArgumentException("请核对起止节次。");
    return a == b ? "" + a : a + "-" + b;
  }

  public static int clock(String s) {
    if (!s.matches("\\d{1,2}:\\d{2}")) throw new IllegalArgumentException("上课时间请按 08:50 这样的格式填写。");
    String[] fields = s.split(":");
    int h = Integer.parseInt(fields[0]), m = Integer.parseInt(fields[1]);
    if (h > 23 || m > 59) throw new IllegalArgumentException("钟点无效，请核对上课时间。");
    return h * 60 + m;
  }

  private static void clockQuoted(String value, String source) {
    Matcher m = Pattern.compile("(?<!\\d)(\\d{1,2}:\\d{2})(?!\\d)").matcher(source);
    while (m.find()) if (clock(m.group(1)) == clock(value)) return;
    throw new IllegalArgumentException("上课钟点缺少原文依据，请核对作息。");
  }

  public static void times(String start, String end) {
    if (clock(end) <= clock(start)) throw new IllegalArgumentException("结束时间必须晚于开始时间。");
  }

  private static String courseScope(String source, String title, String proof) {
    if (!source.contains("[x")) return source;
    String[] lines = source.split("\n");
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i].replaceFirst("^\\[[^]]+\\]\\s*", "");
      if (!normalized(line).equals(normalized(title))) continue;
      StringBuilder block = new StringBuilder(i > 0 ? lines[i - 1] + "\n" : "");
      block.append(lines[i]).append("\n");
      for (int j = i + 1; j < lines.length; j++) {
        String content = lines[j].replaceFirst("^\\[[^]]+\\]\\s*", "").trim();
        if (content.startsWith("【星期") || content.matches("\\d{1,2}(?:-\\d{1,2})?")) break;
        block.append(lines[j]).append("\n");
      }
      if (normalized(block.toString()).contains(normalized(proof))) return block.toString();
    }
    throw new IllegalArgumentException("课程与周次的行对应还需要核对，请重新识别。");
  }

  public static Proposal parse(String answer, String source) {
    if (answer == null || answer.length() > 60000)
      throw new IllegalArgumentException("模型回复不完整，请重试。");
    JsonObject data =
        JsonParser.parseString(
                answer
                    .trim()
                    .replaceFirst("^[\\x60]{3}(?:json)?\\s*", "")
                    .replaceFirst("\\s*[\\x60]{3}$", ""))
            .getAsJsonObject();
    Proposal p = new Proposal();
    p.semester = text(data, "semester");
    if (!data.has("courses") || data.get("courses").isJsonNull())
      throw new IllegalArgumentException("没有识别出课程。请检查提取内容或重新选择文件。");
    for (JsonElement row : data.getAsJsonArray("courses")) {
      if (p.rules.size() >= 80) throw new IllegalArgumentException("课程规则过多，请按学期分批导入。");
      JsonObject o = row.getAsJsonObject();
      Rule r = new Rule();
      r.title = text(o, "title");
      quoted(r.title, source);
      if (r.title.length() > 100) throw new IllegalArgumentException("课程名称太长，请核对。");
      r.weekday = o.get("weekday").getAsInt();
      if (r.weekday < 1 || r.weekday > 7) throw new IllegalArgumentException("星期信息需要核对。");
      String scope = source;
      if (source.contains("【星期")) {
        String label = "星期" + "一二三四五六日".charAt(r.weekday - 1);
        Matcher group = Pattern.compile("【" + label + "】([\\s\\S]*?)(?=【星期|$)").matcher(source);
        boolean found = false;
        while (group.find())
          if (normalized(group.group(1)).contains(normalized(r.title))
              && normalized(group.group(1)).contains(normalized(text(o, "weeks_evidence")))) {
            found = true;
            scope = group.group(1);
          }
        if (!found) throw new IllegalArgumentException("课程的星期归属与表格单元格不一致，请重新识别。");
      }
      scope = courseScope(scope, r.title, text(o, "weeks_evidence"));
      r.period = period(text(o, "period"));
      quoted(r.period, scope);
      r.weeks = text(o, "weeks");
      String proof = text(o, "weeks_evidence");
      quoted(proof, source);
      if (!weeks(r.weeks).equals(weeks(proof)))
        throw new IllegalArgumentException("周次与原文不一致，请重新识别。");
      r.location = text(o, "location");
      if (r.location.equals("未排地点") || r.location.equals("待定")) r.location = "";
      if (!r.location.isEmpty()) quoted(r.location, scope);
      r.start = text(o, "start");
      r.end = text(o, "end");
      if (!r.start.isEmpty() || !r.end.isEmpty()) {
        times(r.start, r.end);
        clockQuoted(r.start, scope);
        clockQuoted(r.end, scope);
      }
      p.rules.add(r);
    }
    if (p.rules.isEmpty()) throw new IllegalArgumentException("没有读到课程规则，请换一种文字版文件。");
    // An individual course's remark is not a school-wide bell schedule.
    if (data.has("section_times")
        && !data.get("section_times").isJsonNull()
        && Pattern.compile("统一作息|学校作息|节次时间表|上课时间表").matcher(source).find())
      p.bells = readBells(data.getAsJsonArray("section_times"), source);
    if (data.has("warnings") && !data.get("warnings").isJsonNull())
      for (JsonElement w : data.getAsJsonArray("warnings")) {
        String s = w.getAsString();
        if (p.warnings.size() < 8 && !s.isEmpty())
          p.warnings.add(s.substring(0, Math.min(s.length(), 180)));
      }
    return p;
  }

  public static List<Bell> readBells(JsonArray rows, String source) {
    List<Bell> result = new ArrayList<>();
    for (JsonElement element : rows) {
      JsonObject o = element.getAsJsonObject();
      Bell b = new Bell(period(text(o, "period")), text(o, "start"), text(o, "end"));
      times(b.start, b.end);
      clockQuoted(b.start, source);
      clockQuoted(b.end, source);
      result.add(b);
    }
    return result;
  }

  public static List<String> missingPeriods(List<Rule> rules, List<Bell> bells) {
    Set<String> present = new HashSet<>();
    for (Bell b : bells) present.add(period(b.period));
    Set<String> needed = new LinkedHashSet<>();
    for (Rule r : rules)
      if (r.start.isEmpty() && !present.contains(period(r.period))) needed.add(period(r.period));
    return new ArrayList<>(needed);
  }

  public static final class Preview {
    public final List<Event> events = new ArrayList<>();
    public int past, duplicates, conflicts, total;
    private final long revision;

    private Preview(long revision) {
      this.revision = revision;
    }

    public State commit(State current, boolean reminders, long now) {
      if (current.revision != revision) throw new IllegalStateException("日程已有变化，请重新查看导入预览。");
      State next = current.copy();
      for (Event item : events) {
        Event e = item.copy();
        e.origin.confirmed = now;
        next.events.add(e);
        if (reminders) next.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
      }
      next.log("从 AI 课表确认导入 " + events.size() + " 次课程", now);
      next.revision = current.revision + 1;
      return next;
    }
  }

  public static Preview expand(
      Proposal p,
      Set<Integer> selected,
      String monday,
      List<Bell> bells,
      State current,
      boolean includePast,
      long now) {
    LocalDate first = LocalDate.parse(monday);
    if (first.getDayOfWeek() != DayOfWeek.MONDAY)
      throw new IllegalArgumentException("第一教学周的起始日应是周一，请按校历核对。");
    if (selected.isEmpty()) throw new IllegalArgumentException("请至少选择一条课程规则。");
    List<Rule> rules = new ArrayList<>();
    for (int index : selected) rules.add(p.rules.get(index));
    List<String> missing = missingPeriods(rules, bells);
    if (!missing.isEmpty())
      throw new IllegalArgumentException(
          "还缺第 " + String.join("、", missing) + " 节的上课钟点。请填写或粘贴学校作息表。");
    Map<String, Bell> lookup = new HashMap<>();
    for (Bell b : bells) {
      times(b.start, b.end);
      lookup.put(period(b.period), b);
    }
    Preview result = new Preview(current.revision);
    Set<String> seen = new HashSet<>();
    for (Fixed f : current.fixed) seen.add(f.title + "/" + f.window.start + "/" + f.window.end);
    for (Event e : current.events) if (e.active()) seen.add(e.title + "/" + e.start + "/" + e.end);
    for (Rule r : rules) {
      if (r.weekday < 1 || r.weekday > 7) throw new IllegalArgumentException("请核对星期。");
      Bell b =
          r.start.isEmpty() ? lookup.get(period(r.period)) : new Bell(r.period, r.start, r.end);
      times(b.start, b.end);
      for (int week : weeks(r.weeks)) {
        if (++result.total > 2048) throw new IllegalArgumentException("课次过多，请分学期导入。");
        LocalDate date = first.plusWeeks(week - 1).plusDays(r.weekday - 1);
        long midnight = Time.at(date, 0, 0),
            start = midnight + clock(b.start),
            end = midnight + clock(b.end);
        if (!includePast && end <= now) {
          result.past++;
          continue;
        }
        String key = r.title + "/" + start + "/" + end;
        if (!seen.add(key)) {
          result.duplicates++;
          continue;
        }
        boolean collision = !ContextHub.conflict(current, new Window(start, end), null).isEmpty();
        for (Event previous : result.events)
          if (previous.occupied().overlaps(new Window(start, end))) collision = true;
        if (collision) result.conflicts++;
        Event e = new Event(UUID.randomUUID().toString(), r.title, r.location, start, end, 0, 0);
        Origin o = e.origin = new Origin();
        o.source = "AI课表导入";
        o.agent = "学习";
        o.project = r.title;
        o.group = "timetable-" + monday;
        o.order = 1;
        o.total = 1;
        o.lead = Model.DEFAULT_LEAD;
        o.beforeStart = true;
        o.collected = now;
        o.usedModel = true;
        o.scope = "第" + week + "周 · " + r.describe();
        e.evidence = o.scope;
        e.validate();
        result.events.add(e);
      }
    }
    result.events.sort(Comparator.comparingLong(e -> e.start));
    return result;
  }
}
