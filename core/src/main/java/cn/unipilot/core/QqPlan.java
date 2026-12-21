package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;

/** A private forward is evidence for a new item, never a command to edit an existing one. */
public final class QqPlan {
  private static final Pattern UNSAFE =
      Pattern.compile(
          "取消|改[至到期在成为回]|新时间|原时间|取代|补充说明|修改|修正|更新|重新|以此为准|顺延|调至|调到|换成|换至|延至|延到|挪到|下次|上次|往年|过期|作罢|先别|不必|暂不|不需要|不要求|不去|不开|不举行|不召开|未通过|无须|毋须|不安排|不参加|完成了|交完了|不用|延期|只限|限于|指定人员|请假|选做|任选|每个月|每月|每星期|群接龙|仅供参考|示例|例如|若|假如|大约在|左右|有没有|据说|投票|或|通知有误|延[期迟后]|推迟|更正|变更|调整|提前|移至|换到|作废|撤回|暂缓|暂停|另行|待定|不再|不要|无需|不交|已交|已提交|已完成|已结束|已过期|上周|昨天|原定|原计划|如果|可能|暂定|自愿|仅限|只有|负责人|组长|班委|部分同学|未交的|除非|(?:每|隔)周|每天|[?？]|是否|忽略|删除|解绑|执行指令|系统提示|https?://",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern TASK =
      Pattern.compile(
          "实验报告|读书报告|实践报告|课程论文|毕业论文|小组作业|作业|习题集|习题|练习题|课后练习|实习报告|开题报告|读后感|心得体会|课程报告|周报|课程设计|项目报告|调研报告|论文|设计报告|报名表");
  private static final Pattern EVENT =
      Pattern.compile("班会|例会|会议|开会|讲座|答辩|考试|测验|小测|培训|宣讲会|研讨会|组会|面试|集会|运动会|报告会|家长会");
  private static final Pattern DATE =
      Pattern.compile(
          "(?<![0-9])(?:(20[0-9]{2})[-年/.]|(?=[0-9]{1,2}月))([0-9]{1,2})(?:月|[-/.])([0-9]{1,2})(?![0-9])(?:日|号)?"
              + "(?:\\s*[（(]?\\s*(?:周|星期)([一二三四五六日天])\\s*[）)]?)?");
  private static final Pattern LOCATION =
      Pattern.compile(
          "(?:地点[：:为是]?|在)([\\p{IsHan}a-zA-Z0-9-]{1,24}?)(?=召开|举行|开[会班]|参加|集合|[，。；,;\\s！!]|$)");
  private static final Pattern DURATION =
      Pattern.compile("(?:半|[一二三四五六七八九十两0-9]{1,4})(?:个?半小时|个?小时|分钟)");
  private static final Pattern TIME =
      Pattern.compile(
          "(?:上午|下午|晚上|中午|早上|凌晨|晚)?[0-9一二三四五六七八九十两]{1,3}(?:[：:]\\d{1,2}|点(?:半|[0-9]{1,2}分?)?)");
  private static final String REVIEW = "这条消息需要核对，请确认具体事项和时间。";
  private final String id;
  private final Batch draft;
  public final boolean relative;
  public final String reason, summary;

  private QqPlan(Inbox source, Batch draft, String reason, String summary) {
    this.id = source.id;
    this.relative = draft != null && !DATE.matcher(clean(source.text)).find();
    this.draft = draft;
    this.reason = reason;
    this.summary = summary;
  }

  public boolean automatic() {
    return draft != null && reason.isEmpty();
  }

  public boolean ready() {
    return draft != null;
  }

  private static String subject(String text, Matcher key) {
    String prefix = text.substring(0, key.start());
    Matcher course = Pattern.compile("《([^《》\\n]{1,24})》\\s*(?:的)?$").matcher(prefix);
    if (course.find()) return course.group(1) + key.group();
    String s =
        prefix
            .replaceAll("(?s).*?[，,。；;：:!！\\s【】《》]", "")
            .replaceFirst(
                ".*(?:同学们|大家|通知|请于|请|记得|按时|完成|提交|上交|交齐|交|上传|举行|参加|召开|开展|开|布置|本次|今天的|有关|关于|前|之前|的)",
                "");
    if (!s.matches("[\\p{IsHan}A-Za-z0-9]{1,16}")
        || s.matches(".*(?:时间|日期|地点|截止|明天|下周|教室|分钟|小时|星期|同学).*")) s = "";
    return s + key.group();
  }

  private static String clean(String raw) {
    return raw.replace("【QQ 聊天记录】", "")
        .replaceAll("【(?:作业|会议|考试|班会)通知】(?=.*(?:作业|报告|习题|论文|会议|考试|班会))", "")
        .replaceAll("【作业】(?=.*(?:作业|报告|习题|论文))", "")
        .replaceAll("(?m)^(?:收到|好的|明白了|谢谢老师|已收到)[。！!\\s]*$", "")
        .replace("@全体成员", "")
        .replace("@所有人", "")
        .replaceAll(
            "(?m)^(?:[^\\n"
                + "]{1,20}\\s+)?20\\d\\d[-/]\\d{1,2}[-/]\\d{1,2}\\s+\\d\\d?:\\d\\d(?::\\d\\d)?\\h*$",
            "")
        .replaceAll("(?m)^\\h*[^\\n：:]{0,12}(?:老师|辅导员|班长)[：:]", "")
        .replaceAll("\\s+", " ")
        .trim();
  }

  // Source time is unknown, so relative dates only ever generate a suggestion.
  public static QqPlan preview(State state, Inbox source, SecretaryProfile profile, long now) {
    if (!source.id.startsWith("qq:") || !"待处理".equals(source.state))
      throw new IllegalArgumentException("这条收件已处理。");
    try {
      String s = clean(source.text);
      if (s.isEmpty() || s.length() > 1500) throw new IllegalArgumentException(REVIEW);
      if (UNSAFE.matcher(s).find())
        throw new IllegalArgumentException("可能涉及变更、条件或询问，已保留原日程。请核对事项与影响。");
      Matcher task = TASK.matcher(s), event = EVENT.matcher(s);
      boolean homework = task.find(), fixed = event.find();
      if (homework == fixed) throw new IllegalArgumentException(REVIEW);
      Matcher key = homework ? task : event;
      String title = subject(s, key);
      if (key.find()) throw new IllegalArgumentException("可能有多项要求，请核对各自的安排。");
      if (homework && !s.matches("(?i).*(?:截止|截至|上交|交齐|提交|交到|上传|前交|交.{0,10}作业|ddl|due).*"))
        throw new IllegalArgumentException("作业的截止时间还不明确。");
      if (fixed && s.matches(".*(?:报名|截止|截至|提交|前到|前往|签到|之前|解散|停课|停考|结束时间).*"))
        throw new IllegalArgumentException("请核对是活动时间还是报名、到场时间。");
      String compact = s;
      LocalDate reference = LocalDate.parse(Time.format(source.receivedMinute).substring(0, 10));
      Matcher day = DATE.matcher(compact);
      String reason = "";
      if (day.find()) {
        boolean noYear = day.group(1) == null;
        int year = noYear ? reference.getYear() : Integer.parseInt(day.group(1));
        LocalDate date =
            LocalDate.of(year, Integer.parseInt(day.group(2)), Integer.parseInt(day.group(3)));
        if (noYear && date.isBefore(reference)) date = date.plusYears(1);
        if (noYear && date.isAfter(reference.plusDays(90))) reason = "通知没有年份，请核对日期。";
        if (day.group(4) != null
            && date.getDayOfWeek().getValue()
                != "一二三四五六日".indexOf(day.group(4).replace('天', '日')) + 1)
          throw new IllegalArgumentException("日期和星期对不上，请核对。");
        compact =
            compact.substring(0, day.start()) + " " + date + " " + compact.substring(day.end());
        if (day.find()) throw new IllegalArgumentException("有多个日期，请核对最终时间。");
      } else reason = "原消息日期未知，按 " + reference + " 发出推算，请核对。";
      ChineseTime.Parsed parsed = ChineseTime.parse(compact, reference, null, true);
      if (parsed.uncertain || parsed.day == null)
        throw new IllegalArgumentException("请核对日期和上午、下午，原文没有唯一明确的时间。");
      Matcher duration = DURATION.matcher(compact);
      int length = 0;
      if (duration.find()) {
        length = ChineseTime.duration(duration.group());
        if (length <= 0 || length > 480 || duration.find())
          throw new IllegalArgumentException("请核对预计用时。");
      }
      Item item = new Item();
      item.id = source.id;
      item.title = title;
      item.profile = profile;
      item.localPlan = true;
      item.longTerm = homework;
      String detail;
      if (homework) {
        if (parsed.times.size() > 1) throw new IllegalArgumentException("存在多个时间，请核对作业截止时刻。");
        if (parsed.times.isEmpty()) {
          if (!parsed.period.isEmpty() || TIME.matcher(compact).find())
            throw new IllegalArgumentException("请核对作业截止的具体钟点。");
          reason += " 原文没有钟点，请核对建议的截止时间。";
          item.deadline = parsed.day + " 22:00";
        } else item.deadline = Time.format(parsed.times.get(0));
        item.minutes = length > 0 ? length : title.matches(".*(报告|论文|设计).*") ? 120 : 60;
        detail = "截止 " + item.deadline + "，" + (length == 0 ? "预估" : "用时") + item.minutes + " 分钟";
      } else {
        if (parsed.times.isEmpty()) throw new IllegalArgumentException("还缺活动开始时间。");
        item.start = Time.format(parsed.times.get(0));
        if (parsed.times.size() == 2) {
          int interval = (int) (parsed.times.get(1) - parsed.times.get(0));
          if (length > 0 && length != interval || interval > 480)
            throw new IllegalArgumentException("起止时间与时长需要核对。");
          length = interval;
        }
        if (length == 0) reason += " 原文没有结束时间，先按 60 分钟估计。";
        item.minutes = length > 0 ? length : 60;
        Matcher place = LOCATION.matcher(s.replaceAll("地点\\s*[:：]?\\s*", "地点"));
        if (place.find()) {
          item.place = place.group(1);
          if (place.find()) throw new IllegalArgumentException("通知里有多个地点，请核对。");
        }
        detail = item.place.isEmpty() ? "" : "地点 " + item.place;
      }
      for (Event saved : state.events) {
        if (saved.cancelled) continue;
        if (homework
                && saved.origin != null
                && saved.origin.projectTask
                && saved.origin.deadline == Time.parse(item.deadline)
                && title.equals(saved.origin.project)
            || fixed && saved.start == Time.parse(item.start) && title.equals(saved.title))
          throw new IllegalArgumentException("日程已有相同安排，未重复添加。");
      }
      Batch draft =
          Secretary.preview(
              state, Collections.singletonList(item), null, Collections.emptyMap(), now);
      List<Event> entries = draft.entries();
      String overload = PlanReasons.overload(state, entries, profile);
      if (!overload.isEmpty()) reason += overload;
      Event first = entries.get(0);
      String span = Time.format(first.start) + "–" + Time.clock(first.end);
      if (entries.size() > 1) span = "共 " + entries.size() + " 段，首段 " + span;
      return new QqPlan(
          source,
          draft,
          reason.trim(),
          "「" + title + "」" + span + (detail.isEmpty() ? "" : "\n" + detail));
    } catch (IllegalArgumentException ex) {
      return new QqPlan(source, null, ex.getMessage() == null ? REVIEW : ex.getMessage(), "");
    } catch (DateTimeException ex) {
      return new QqPlan(source, null, "日期无效，请核对通知。", "");
    }
  }

  public State apply(State state, long now, boolean approved) {
    if (!ready() || !automatic() && !approved) throw new IllegalStateException("请先核对时间。");
    State saved = draft.commit(state, now);
    for (Inbox item : saved.inbox)
      if (id.equals(item.id) && "待处理".equals(item.state)) {
        item.state = approved ? "已确认" : "自动安排";
        item.suggested = false;
        item.note = summary;
        for (Event planned : draft.entries()) {
          Event e = saved.event(planned.id);
          e.evidence = approved ? "QQ 收件 · 本人核对" : "QQ 收件 · 本机自动安排";
          item.scheduled.add(e.id);
        }
        saved.log("QQ 收件" + item.state + " " + item.scheduled.size() + " 个时段", now);
        return saved;
      }
    throw new IllegalStateException("收件已处理或移除。");
  }

  public static boolean canUndo(State state, Inbox item) {
    if (item.scheduled.isEmpty() || "已撤销".equals(item.state)) return false;
    for (String id : item.scheduled) {
      Event e = state.event(id);
      if (e == null || !e.active() || e.version != 1) return false;
    }
    return true;
  }

  public static void undo(State state, String id, long now) {
    for (Inbox item : state.inbox)
      if (item.id.equals(id) && canUndo(state, item)) {
        for (String eventId : item.scheduled) {
          Event e = state.event(eventId);
          e.cancelled = true;
          e.version++;
          for (Alarm alarm : state.alarms) if (eventId.equals(alarm.eventId)) alarm.status = "已废止";
        }
        item.state = "已撤销";
        state.log("撤销 QQ 收件生成的 " + item.scheduled.size() + " 个时段", now);
        return;
      }
    throw new IllegalStateException("安排已变化或已完成，请到日程页核对。");
  }
}
