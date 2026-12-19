package cn.unipilot.core;

import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Local extraction for a single event. A mention of cancellation is never an action. */
public final class NoticeParser {
  private static final Pattern DATE =
      Pattern.compile("(?<!\\d)(20\\d{2})\\s*[-/年]\\s*(\\d{1,2})\\s*[-/月]\\s*(\\d{1,2})(?!\\d)日?");
  private static final Pattern CLOCK =
      Pattern.compile("(?<!\\d)([01]?\\d|2[0-3])\\s*[:：]\\s*([0-5]\\d)(?!\\d|\\s*[:：]\\s*\\d)");
  private static final Pattern RANGE = Pattern.compile("\\s*(?:到|至|[-~—–－～])\\s*");
  private static final Pattern BUFFER =
      Pattern.compile("提前\\s*(\\d{1,3})\\s*分钟(?:签到|到场|到达|入场|报到)?");
  private static final Pattern PLACE =
      Pattern.compile("(?:改在|换到|移至|地点\\s*[:：为是]?|改到|改至)\\s*([^，,。；;！!\\n]{1,80})");
  private static final Pattern RELATIVE =
      Pattern.compile("明天|明晚|明早|后天|今[天晚早]|昨[天晚]|下周|本周|下星期|[周礼拜][一二三四五六日天]|\\d+\\s*月\\s*\\d+\\s*日");
  private static final Pattern TIME_HINT =
      Pattern.compile(
          "\\d{1,2}\\s*[:：]\\s*\\d|[\\d零一二三四五六七八九十两]+\\s*[点时]|中午|早上|晚上|下午|上午|推迟|延期|提前到|时间改|改期");
  private static final Pattern CANCELLATION = Pattern.compile("取消|停止举行|不再举行");
  private static final Pattern CHANGE = Pattern.compile("改到|改为|改在|改至|换到|移至|提前到|推迟|延期|更正|调整|改期|时间改");

  public static final class Draft {
    public String start = "", end = "", location = "";
    public Integer buffer;
    public boolean cancellation, change, needsTime;
    public LocalDate date;
    public List<String> questions = new ArrayList<>(), matchingIds = new ArrayList<>();

    public boolean canReuseTime(Model.Event original) {
      return original != null
          && !needsTime
          && (date == null || Time.format(original.start).startsWith(date.toString()));
    }

    /**
     * A title by itself cannot identify an occurrence. A new, same-title message is not an edit.
     */
    public String suggestedTarget(List<Model.Event> events) {
      if (!change || cancellation || needsTime || date == null || matchingIds.size() != 1)
        return null;
      for (Model.Event e : events) {
        if (e.active()
            && e.id.equals(matchingIds.get(0))
            && Time.format(e.start).startsWith(date.toString())) return e.id;
      }
      return null;
    }
  }

  static boolean hasBuffer(String text, int expected) {
    Matcher m = BUFFER.matcher(text);
    while (m.find()) if (Integer.parseInt(m.group(1)) == expected) return true;
    return false;
  }

  public Draft parse(String text, List<Model.Event> events) {
    if (text == null || text.trim().isEmpty() || text.length() > 12000)
      throw new IllegalArgumentException("请输入 1 至 12000 字的通知");
    Draft d = new Draft();
    d.cancellation = CANCELLATION.matcher(text).find();
    d.change = d.cancellation || CHANGE.matcher(text).find();
    Matcher m = DATE.matcher(text);
    boolean dated = m.find();
    int firstDateStart = dated ? m.start() : -1;
    if (dated) {
      try {
        d.date =
            LocalDate.of(
                Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)));
      } catch (DateTimeException ex) {
        d.questions.add("原文日期无效，请手动核实");
      }
      if (m.find()) {
        d.date = null;
        d.questions.add("同时提到多个日期，请填写变更后的日期和时间");
      }
    }
    String otherText = DATE.matcher(text).replaceAll(" ");
    boolean ambiguousDay =
        RELATIVE.matcher(otherText).find()
            && (d.date == null
                || Pattern.compile("明天|明晚|明早|后天|今[天晚早]|昨[天晚]|下周|下星期|\\d+\\s*月\\s*\\d+\\s*日")
                    .matcher(otherText)
                    .find());
    if (ambiguousDay) d.date = null;
    boolean newDateWithoutClock =
        dated
            && Pattern.compile("(?:改至|改到|改为|推迟至|延期至|移至|换到)\\s*$")
                .matcher(text.substring(0, firstDateStart))
                .find();
    Matcher clock = CLOCK.matcher(text);
    List<String> clocks = new ArrayList<>();
    int firstEnd = 0, secondStart = 0;
    while (clock.find()) {
      if (clocks.isEmpty()) firstEnd = clock.end();
      else if (clocks.size() == 1) secondStart = clock.start();
      clocks.add(
          String.format(
              Locale.ROOT,
              "%02d:%02d",
              Integer.parseInt(clock.group(1)),
              Integer.parseInt(clock.group(2))));
    }
    boolean timeCue = !clocks.isEmpty() || TIME_HINT.matcher(otherText).find() || ambiguousDay;
    if (d.date == null && (timeCue || !d.change) && (!dated || ambiguousDay))
      d.questions.add("请核对完整年月日，转发时间无法确定原文中的相对日期");
    if (d.date != null
        && clocks.size() == 2
        && RANGE.matcher(text.substring(firstEnd, secondStart)).matches()
        && clocks.get(0).compareTo(clocks.get(1)) < 0
        && !Pattern.compile("凌晨|中午|下午|傍晚|晚上").matcher(otherText).find()) {
      d.start = d.date + " " + clocks.get(0);
      d.end = d.date + " " + clocks.get(1);
    } else if (timeCue || !d.change || newDateWithoutClock || dated && d.date == null) {
      d.needsTime = true;
      d.questions.add("请填写本场的开始和结束时间。跨日活动请分别核对日期");
    }
    Matcher buffer = BUFFER.matcher(text);
    if (buffer.find()) {
      int minutes = Integer.parseInt(buffer.group(1));
      if (minutes <= 180 && !buffer.find()) d.buffer = minutes;
      else d.questions.add("请核对本人需提前到场的分钟数");
    }
    Matcher place = PLACE.matcher(text);
    Set<String> locations = new LinkedHashSet<>();
    while (place.find()) {
      String value = place.group(1).trim();
      if (value.isEmpty()
          || CLOCK.matcher(value).find()
          || TIME_HINT.matcher(value).find()
          || RELATIVE.matcher(value).find()
          || DATE.matcher(value).find()
          || CANCELLATION.matcher(value).find()
          || value.contains("不变")
          || value.contains("待定")) continue;
      locations.add(value);
    }
    if (locations.size() == 1) d.location = locations.iterator().next();
    if (locations.size() > 1) d.questions.add("原文有多处地点，请指定本场地点");
    for (Model.Event e : events) if (e.active() && text.contains(e.title)) d.matchingIds.add(e.id);
    if (d.change && d.suggestedTarget(events) == null) d.questions.add("请指定原事项，核实日期、地点与场次");
    if (!d.change && !d.matchingIds.isEmpty()) d.questions.add("已有同名活动，请选择更新原场次或另建一场");
    if (text.contains("仅") || text.contains("组长") || text.contains("负责人"))
      d.questions.add("有角色限制，请确认该条要求是否适用于本人");
    if (d.cancellation) d.questions.add("提到取消，请核对是整场活动还是某个环节。取消整场需本人勾选");
    return d;
  }
}
