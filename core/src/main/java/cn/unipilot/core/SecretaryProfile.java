package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;

/** User-authored preferences. Never attach this object or its notes to a model request. */
public final class SecretaryProfile {
  public int tone;
  public int dailyMinutes = 180, examBufferHours = 24;
  public int first = 480, last = 1320, lead = Model.DEFAULT_LEAD;
  public Map<String, String> topics = new LinkedHashMap<>();
  public List<String> notes = new ArrayList<>();
  private static final String CLOCK = "([0-2]?\\d[:：][0-5]\\d)";
  private static final Pattern HOURS =
      Pattern.compile("^(?:每天|日程|作息|安排时间)?" + CLOCK + "(?:到|至|[-–~])" + CLOCK + "(?:之间|安排)?$");
  private static final Pattern REMINDER =
      Pattern.compile("^(?:默认)?(?:提前)([0-9一二三四五六七八九十两]{1,3})分钟提醒(?:我)?$");
  private static final Pattern PERIOD =
      Pattern.compile("^(?:我)?(?:喜欢|习惯|希望|优先|尽量)?(?:在)?(早上|上午|下午|晚上)(.{1,30})$");
  private static final Pattern REVERSE =
      Pattern.compile("^(.{1,30}?)(?:尽量|优先|喜欢|习惯|一般|通常)?(?:安排在|放在|排在)(早上|上午|下午|晚上)$");

  public static String clock(int n) {
    return String.format(Locale.ROOT, "%02d:%02d", n / 60, n % 60);
  }

  public static int minute(String s) {
    String[] parts = s.trim().split("[:：]", -1);
    if (parts.length != 2 || !parts[0].matches("[0-9]{1,2}") || !parts[1].matches("[0-9]{2}"))
      throw new IllegalArgumentException("时间请用 09:00 这样的格式");
    int h = Integer.parseInt(parts[0]), m = Integer.parseInt(parts[1]);
    if (h > 23 || m > 59) throw new IllegalArgumentException("请检查时间，小时应在 0 到 23 之间");
    return h * 60 + m;
  }

  public String hours() {
    return clock(first) + "–" + clock(last);
  }

  public String describe() {
    return "灵活安排 "
        + hours()
        + "，默认提前 "
        + lead
        + " 分钟提醒。分日任务每天合计以 "
        + dailyMinutes
        + " 分钟为目标，考前尽量预留 "
        + examBufferHours
        + " 小时。"
        + (lines().isEmpty() ? "" : "\n" + lines());
  }

  public String lines() {
    List<String> all = new ArrayList<>();
    for (Map.Entry<String, String> e : topics.entrySet())
      all.add(e.getKey() + "优先安排在" + e.getValue());
    all.addAll(notes);
    return String.join("\n", all);
  }

  public static SecretaryProfile edit(String from, String to, String advance, String lines) {
    SecretaryProfile p = new SecretaryProfile();
    p.first = minute(from);
    p.last = minute(to);
    if (p.first >= p.last) throw new IllegalArgumentException("结束时间需要晚于开始时间");
    if (!advance.matches("[0-9]{1,3}")) throw new IllegalArgumentException("提醒请填 1–180 分钟");
    p.lead = Integer.parseInt(advance);
    if (p.lead < 1 || p.lead > 180) throw new IllegalArgumentException("提醒请填 1–180 分钟");
    for (String line : lines.split("\n")) if (!line.trim().isEmpty()) p.remember(line.trim());
    return p;
  }

  public String remember(String raw) {
    String text = raw.trim().replaceFirst("[。！!]+$", "");
    if (text.isEmpty() || text.length() > 100 || text.contains("\n"))
      throw new IllegalArgumentException("一次请记一条，最多 100 个字");
    if (!PrivacyFilter.mask(text).equals(text))
      throw new IllegalArgumentException("这条内容可能包含隐私，暂时没有记住。请只告诉我作息或偏好。");
    String compact = text.replaceAll("\\s+", "");
    Matcher hours = HOURS.matcher(compact),
        reminder = REMINDER.matcher(compact),
        period = PERIOD.matcher(compact),
        reverse = REVERSE.matcher(compact);
    if (hours.matches()) {
      int a = minute(hours.group(1)), b = minute(hours.group(2));
      if (a >= b) throw new IllegalArgumentException("结束时间需要晚于开始时间");
      first = a;
      last = b;
      return "灵活事项会安排在 " + hours() + "。";
    }
    if (reminder.matches()) {
      int n = ChineseTime.number(reminder.group(1));
      if (n < 1 || n > 180) throw new IllegalArgumentException("提醒请填 1–180 分钟");
      lead = n;
      return "以后默认提前 " + lead + " 分钟提醒。";
    }
    if (reverse.matches() || period.matches()) {
      String title = reverse.matches() ? reverse.group(1) : period.group(2);
      String when = reverse.matches() ? reverse.group(2) : period.group(1);
      if (when.equals("早上")) when = "上午";
      if (!topics.containsKey(title) && topics.size() + notes.size() >= 30)
        throw new IllegalArgumentException("最多保留 30 条，请先整理一下记忆。");
      topics.put(title, when);
      return "「" + title + "」优先安排在" + when + "，你指定时间时听你的。";
    }
    if (!notes.contains(text)) {
      if (topics.size() + notes.size() >= 30)
        throw new IllegalArgumentException("最多保留 30 条，请先整理一下记忆。");
      notes.add(text);
    }
    return "已记为本机备忘。随时可以问我“你记得什么”。";
  }

  public boolean forget(String key) {
    return topics.remove(key) != null || notes.remove(key);
  }

  public String preferred(String title) {
    String match = "";
    String normalized = title.replace("阅读", "读").replace("学习", "学");
    for (String tag : topics.keySet()) {
      String name = tag.replace("阅读", "读").replace("学习", "学");
      if (normalized.contains(name) && tag.length() > match.length()) match = tag;
    }
    return topics.getOrDefault(match, "");
  }

  Window preferredWindow(LocalDate day, String title, Window allowed) {
    String period = preferred(title);
    if (period.isEmpty()) return null;
    long from = Time.at(day, period.equals("上午") ? 0 : period.equals("下午") ? 13 : 19, 0);
    long to = Time.at(day, period.equals("上午") ? 12 : period.equals("下午") ? 18 : 23, 0);
    long a = Math.max(from, allowed.start), b = Math.min(to, allowed.end);
    return a < b ? new Window(a, b) : null;
  }
}
