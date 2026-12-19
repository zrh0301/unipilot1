package cn.unipilot.core;

import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Live utterances may use the phone clock. Imported text has no trusted relative timestamp. */
public final class ChineseTime {
  private ChineseTime() {}

  private static final String NUMBER = "[零〇一二三四五六七八九十两\\d]{1,4}";
  private static final Pattern DAY =
      Pattern.compile(
          "(?<!\\d)(20\\d{2})[-年/](\\d{1,2})[-月/](\\d{1,2})(?!\\d)日?|今天|今晚|今早|明天|明晚|明早|后天|后晚|(?:下|本|这)?(?:周|星期)[一二三四五六日天]");
  private static final Pattern CLOCK =
      Pattern.compile(
          "(?<!\\d)(凌晨|早上|上午|中午|下午|傍晚|晚上|晚|早)?\\s*("
              + NUMBER
              + ")(?:[:：](\\d{1,2})(?!\\d)|[点时](半|一刻|三刻|"
              + NUMBER
              + "分?)?(?!间))");
  private static final Pattern DURATION =
      Pattern.compile("(" + NUMBER + "|半)\\s*(个半小时|个?小时|分钟|分(?!析)|刻钟)");
  private static final Pattern LEAD = Pattern.compile("提前\\s*(" + NUMBER + "|半)\\s*(个?小时|分钟|分)");
  private static final Pattern TRAVEL =
      Pattern.compile("(?:路上|路程|步行|走路|通勤)\\s*(?:需要|要|约)?\\s*(" + NUMBER + "|半)\\s*(个?小时|分钟|分)");

  public static int number(String n) {
    if (n == null || n.isEmpty()) return 0;
    if (n.matches("\\d+")) return Integer.parseInt(n);
    n = n.replace('两', '二').replace('〇', '零');
    int ten = n.indexOf('十');
    if (ten >= 0)
      return (ten == 0 ? 1 : number(n.substring(0, ten))) * 10 + number(n.substring(ten + 1));
    int v = 0;
    for (char x : n.toCharArray()) {
      int d = "零一二三四五六七八九".indexOf(x);
      if (d < 0) throw new IllegalArgumentException("请用数字说明时间");
      v = v * 10 + d;
    }
    return v;
  }

  private static int minutes(Matcher m) {
    String unit = m.group(2);
    if (m.group(1).equals("半")) return unit.contains("小时") ? 30 : 0;
    int n = number(m.group(1));
    if (unit.contains("小时")) return n * 60 + (unit.contains("半") ? 30 : 0);
    if (unit.equals("刻钟")) return n * 15;
    return n;
  }

  public static int lead(String s) {
    Matcher m = LEAD.matcher(s);
    return m.find() ? minutes(m) : 0;
  }

  public static int travel(String s) {
    Matcher m = TRAVEL.matcher(s);
    return m.find() ? minutes(m) : 0;
  }

  public static int duration(String s) {
    String text = TRAVEL.matcher(LEAD.matcher(s).replaceAll("")).replaceAll("");
    text = CLOCK.matcher(text).replaceAll(" ");
    Matcher m = DURATION.matcher(text);
    if (!m.find()) return 0;
    int value = minutes(m);
    if (m.group(2).contains("小时")) {
      int end = m.end();
      if (m.find() && m.start() == end && m.group(2).startsWith("分")) value += minutes(m);
    }
    return value;
  }

  public static final class Parsed {
    public LocalDate day;
    public final List<Long> times = new ArrayList<>();
    public String period = "";
    public boolean uncertain, explicitDate;

    public Model.Window suggestedRange() {
      if (day == null || uncertain || !times.isEmpty()) return null;
      switch (period) {
        case "早":
          return new Model.Window(Time.at(day, 6, 0), Time.at(day, 9, 0));
        case "上午":
          return new Model.Window(Time.at(day, 8, 0), Time.at(day, 12, 0));
        case "下午":
          return new Model.Window(Time.at(day, 14, 0), Time.at(day, 18, 0));
        case "晚":
          return new Model.Window(Time.at(day, 18, 0), Time.at(day, 22, 0));
        default:
          return null;
      }
    }
  }

  public static Parsed parse(String input, LocalDate today, LocalDate previous, boolean live) {
    String s =
        input
            .replace("点钟", "点")
            .replace("明儿", "明天")
            .replace("明天晚上", "明晚")
            .replace("今天晚上", "今晚")
            .replace("后天晚上", "后晚");
    Parsed p = new Parsed();
    p.day = previous;
    Matcher d = DAY.matcher(s);
    int dates = 0;
    while (d.find()) {
      dates++;
      String word = d.group();
      try {
        if (d.group(1) != null) {
          p.day =
              LocalDate.of(
                  Integer.parseInt(d.group(1)),
                  Integer.parseInt(d.group(2)),
                  Integer.parseInt(d.group(3)));
          p.explicitDate = true;
        } else if (!live) {
          p.uncertain = true;
        } else if (word.startsWith("今")) p.day = today;
        else if (word.startsWith("明")) p.day = today.plusDays(1);
        else if (word.startsWith("后")) p.day = today.plusDays(2);
        else {
          int weekday = "一二三四五六日".indexOf(word.replace('天', '日').charAt(word.length() - 1)) + 1;
          int delta = weekday - today.getDayOfWeek().getValue();
          if (word.startsWith("下")) delta += 7;
          else if (delta < 0 && !word.startsWith("本") && !word.startsWith("这")) delta += 7;
          p.day = today.plusDays(delta);
        }
      } catch (DateTimeException e) {
        p.uncertain = true;
      }
    }
    if (dates > 1
        || Pattern.compile("\\d+月\\d+日").matcher(DAY.matcher(s).replaceAll("")).find()
        || s.contains("周末")) p.uncertain = true;
    if (p.uncertain) {
      p.day = null;
      return p;
    }
    if (s.contains("晚上")
        || s.contains("傍晚")
        || s.contains("明晚")
        || s.contains("今晚")
        || s.contains("后晚")) p.period = "晚";
    else if (s.contains("下午")) p.period = "下午";
    else if (s.contains("上午")) p.period = "上午";
    else if (s.contains("早")) p.period = "早";
    Matcher time = CLOCK.matcher(s);
    int last = 0;
    while (time.find()) {
      if (time.start() > 0 && s.charAt(time.start() - 1) == '小') continue;
      if (!p.times.isEmpty() && !s.substring(last, time.start()).trim().matches("到|至|[-~—–－～]")) {
        p.uncertain = true;
        break;
      }
      last = time.end();
      String prefix = time.group(1) == null ? p.period : time.group(1);
      int h = number(time.group(2)), min = 0;
      String minute = time.group(4);
      if (time.group(3) != null) min = Integer.parseInt(time.group(3));
      else if (minute != null)
        min =
            minute.equals("半")
                ? 30
                : minute.equals("一刻")
                    ? 15
                    : minute.equals("三刻") ? 45 : number(minute.replace("分", ""));
      if (h < 12 && (prefix.contains("晚") || prefix.equals("下午") || prefix.equals("中午") && h < 6))
        h += 12;
      if (time.group(3) == null && prefix.isEmpty() && h > 0 && h < 12
          || h > 23
          || min > 59
          || p.day == null) {
        p.uncertain = true;
        break;
      }
      p.times.add(Time.at(p.day, h, min));
    }
    if (p.times.size() > 2 || p.times.size() == 2 && p.times.get(0) >= p.times.get(1))
      p.uncertain = true;
    if (p.uncertain) p.times.clear();
    return p;
  }
}
