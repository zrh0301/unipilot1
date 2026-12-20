package cn.unipilot.core;

import cn.unipilot.core.Secretary.Item;
import java.time.LocalDate;
import java.util.regex.*;

/**
 * A single explicit spoken change. Matching a target and approving a calendar write are separate.
 */
public final class Correction {
  private static final String SPAN = "(?:半|[零一二三四五六七八九十两]{1,3}|[0-9]{1,3})(?:个半小时|个?小时|分钟)";
  private static final String DAY = "(?:今天|明天|后天|(?:下|本|这)?周[一二三四五六日天])";
  private static final String WHEN =
      "(?:"
          + DAY
          + "?(?:(?:上午|下午|晚上|早上|中午)?(?:[0-2]?\\d[:：][0-5]\\d|[一二两三四五六七八九十0-9]{1,3}点(?:半|一刻|三刻|[0-5]?\\d分)?)|上午|下午|晚上|早上)|"
          + DAY
          + "|明晚|今晚|明早)";
  private static final Pattern CHANGE =
      Pattern.compile(
          "^([^，,。！？?]{0,50}?)(改到|改成|改为|换到|换成|推迟到|挪到|移到|放到|提前到|还是|缩短到|缩短为|只要|延长到|推迟|延后|提前|往后挪|往前挪|延长|增加|缩短|减少|多[写读看学练做]?|少[写读看学练做]?)("
              + SPAN
              + "|"
              + WHEN
              + "|一下)(?:开始)?$");
  private static final Pattern DROP =
      Pattern.compile("^([^，,。！？?]{0,50}?)(?:先|暂时)?(?:不(?:学|做|写|读|练|看|排|安排|去)了|算了|不要了|取消了)$");

  public final String target;
  public final boolean remove;
  private final String verb, value;

  private Correction(String target, String verb, String value, boolean remove) {
    this.target =
        target
            .replaceFirst("^(?:把|将)", "")
            .replaceAll("[「」“”]", "")
            .replaceFirst("^(?:刚才的?|之前的?)?(?:那[个项件]|这[个项件])(?:任务|安排|日程)?$", "")
            .replaceFirst("^(?:它|时间|刚才的|刚才那件事)$", "");
    this.verb = verb;
    this.value = value;
    this.remove = remove;
  }

  public static boolean undo(String input) {
    return input
        .replaceAll("\\s+", "")
        .matches(
            "(?:算了[，,]?)?(?:撤销(?:上一步|刚才的修改|刚才的安排|刚才的保存)?|恢复(?:到)?(?:刚才|之前|原来)(?:那个|的安排|的|那版)?|改回去|还是按原来的)[吧。！!]*");
  }

  public static Correction drop(String target) {
    return new Correction(target, "", "", true);
  }

  public static Correction parse(String input) {
    String text =
        input
            .replaceAll("\\s+", "")
            .replaceFirst("[吧啦。！!]+$", "")
            .replaceFirst("[，,]?(?:其他|其它|其余)(?:都|条件)?不变$", "")
            .replaceFirst("^(?:不对|说错了|我说错了|刚才说错了|不是[^，,。]{1,16})[，,]", "")
            .replaceFirst("^(?:那就|那么|就|请帮我|帮我|请|麻烦你|再)", "")
            .replaceFirst("^是", "改到");
    if (text.matches(".*(?:不要改|不想|别|不用|不要把|不改|如果|能否|是否|可以|取消提醒|提醒我|别取消).*")) return null;
    Matcher drop = DROP.matcher(text);
    if (drop.matches()) return drop(drop.group(1));
    if (text.matches("(?:先)?取消(?:这项|这件事|这个|那个|草稿)")) return drop("");
    Matcher m = CHANGE.matcher(text);
    if (!m.matches()) return null;
    String target = m.group(1).replaceFirst("(?:再|先|就)$", "");
    String v = m.group(2), arg = m.group(3);
    if (target.matches(".*(?:不|没|勿|让|应该|要|请|取消|删除)$")) return null;
    if (arg.equals("一下") && !v.matches("推迟|提前|往后挪|往前挪|延后")) return null;
    if (!arg.matches(SPAN + "|一下") && !v.matches("改到|改成|改为|换到|换成|推迟到|挪到|移到|放到|提前到|还是")) return null;
    return new Correction(target, v, arg, false);
  }

  public boolean matches(String title) {
    String name = title.replaceAll("\\s+", "").replace("阅读", "读"), key = target.replace("阅读", "读");
    return key.isEmpty() || name.equals(key) || key.length() >= 2 && name.contains(key);
  }

  public boolean needsDelay() {
    return value.equals("一下");
  }

  public Correction minutes(int amount) {
    return new Correction(target, verb, amount + "分钟", false);
  }

  public Item apply(Item item, long now) {
    if (remove || item.longTerm) throw new IllegalArgumentException("分日计划请在任务卡上调整具体步骤。");
    Item changed = Replanning.copy(item);
    if (value.matches(SPAN)) {
      int length = ChineseTime.duration(value);
      if (length < 1 || length > 1440)
        throw new IllegalArgumentException("请给我一个 1 到 1440 分钟之间的时长。");
      if (verb.matches("往后挪|往前挪|提前|延后|推迟")) {
        if (item.start.isEmpty()) throw new IllegalArgumentException("还没有确定开始时间，想改到几点？");
        long base = Time.parse(item.start);
        changed.start = Time.format(base + (verb.matches("提前|往前挪") ? -length : length));
        changed.date = changed.start.substring(0, 10);
        changed.from = changed.until = "";
      } else {
        boolean more = verb.matches("多.*|延长|增加"), less = verb.matches("少.*|缩短|减少");
        if ((more || less) && item.minutes == 0)
          throw new IllegalArgumentException("原来的时长还没确定，一共想安排多久？");
        changed.minutes = more ? item.minutes + length : less ? item.minutes - length : length;
        if (changed.minutes <= 0 || changed.minutes > 1440)
          throw new IllegalArgumentException("这样改完时长不合适，一共要留多少分钟？");
      }
      return changed;
    }
    LocalDate today = LocalDate.parse(Time.format(now).substring(0, 10));
    LocalDate previous = item.date.isEmpty() ? today : LocalDate.parse(item.date);
    ChineseTime.Parsed parsed = ChineseTime.parse(value, today, previous, true);
    if (parsed.uncertain || parsed.day == null)
      throw new IllegalArgumentException("这个时间我没听准。请告诉我是上午还是下午、具体几点。");
    changed.date = parsed.day.toString();
    changed.from = changed.until = "";
    Model.Window range = parsed.suggestedRange();
    if (!parsed.times.isEmpty()) changed.start = Time.format(parsed.times.get(0));
    else if (range != null) {
      changed.start = "";
      changed.from = Time.format(range.start);
      changed.until = Time.format(range.end);
    } else if (!item.start.isEmpty()) changed.start = changed.date + item.start.substring(10);
    else {
      if (!item.from.isEmpty()) changed.from = changed.date + item.from.substring(10);
      if (!item.until.isEmpty()) changed.until = changed.date + item.until.substring(10);
    }
    return changed;
  }
}
