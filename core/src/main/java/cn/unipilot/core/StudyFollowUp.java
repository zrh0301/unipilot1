package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;

/** A local conversation about one existing study session. No calendar changes here. */
public final class StudyFollowUp {
  public String message, eventId;
  public int minutes;
  public boolean pending, finished;
  public long from, version;
  private final List<String> choices = new ArrayList<>();
  private String report;

  private static final Pattern FRACTION =
      Pattern.compile("(?:完成了?|做了|学了|写了|看了|还差|还剩)(?:大约|大概)?([0-9]{1,3})[%％]");
  private static final Pattern PROGRESS =
      Pattern.compile(
          "(?:完成了?|做了|学了|写了|看了)(?=(?:大约|大概)?[0-9]{1,3}[%％])|没(?:有|能|来得及)?(?:完成|做完|学完|复习完|写完|看完|做|学|开始)|未(?:能)?完成|没来得及|补排|只(?:学|做|完成|看|写|复习)了|还(?:剩|差)");
  private static final Pattern LEFT = Pattern.compile("还剩下?|还差|还需要|还要|还有|剩下|还得");
  private static final Pattern CHOICE = Pattern.compile("^第?([一二三四五两1-5])(?:个|项|条|段)?(?=$|[,，。])");

  private StudyFollowUp(String message) {
    this.message = message;
  }

  public static StudyFollowUp select(Event e) {
    StudyFollowUp result =
        new StudyFollowUp(
            "「" + e.title + "」这段原定 " + (e.end - e.start) + " 分钟，还要补多久？可以说“40 分钟”或“全部”。");
    result.eventId = e.id;
    result.version = e.version;
    result.pending = true;
    return result;
  }

  private static boolean eligible(Event e, long now) {
    return CheckIns.eligible(e) && (e.origin.projectTask ? e.start <= now : e.end <= now);
  }

  private static int remaining(Event e, String text) {
    int planned = (int) (e.end - e.start);
    Matcher left = LEFT.matcher(text);
    if (left.find()) text = text.substring(left.end());
    if (text.matches(".*(一半|半份).*")) return (planned + 1) / 2;
    if (text.matches(".*(全部|全没做|一点都没|完全没|没开始|没动|没来得及做).*")) return planned;
    int amount = text.matches("\\d{1,4}") ? Integer.parseInt(text) : ChineseTime.duration(text);
    if (amount == 0) return 0;
    return text.matches(".*(学|做|完成|看|写|复习)了.*") ? Math.max(0, planned - amount) : amount;
  }

  private static StudyFollowUp answer(Event event, String text, long from, long now) {
    if (!eligible(event, now)) return new StudyFollowUp("这个时段已变化，请到任务页重新选择。");
    StudyFollowUp result = select(event);
    result.from = from;
    Matcher fraction = FRACTION.matcher(text);
    if (fraction.find() && !text.matches(".*(?:还差|还剩).*(?:分钟|小时).*")) {
      int percent = Integer.parseInt(fraction.group(1));
      if (percent > 100) {
        result.message = "进度需要在 0% 到 100% 之间。也可以直接说还差多少分钟。";
        return result;
      }
      if (percent == (fraction.group().startsWith("还") ? 0 : 100)) {
        result.pending = false;
        result.finished = true;
        result.message = "看来「" + event.title + "」已经做完了。要标记完成吗？";
        return result;
      }
      if (!fraction.group().startsWith("还")) percent = 100 - percent;
      result.minutes = (int) (((event.end - event.start) * percent + 99) / 100);
    } else result.minutes = remaining(event, text);
    if (result.minutes > 0) {
      result.pending = false;
      result.message = "我会为「" + event.title + "」补排剩余的 " + result.minutes + " 分钟。";
    }
    return result;
  }

  /** Returns null for ordinary conversation. */
  public static StudyFollowUp respond(State state, StudyFollowUp previous, String text, long now) {
    if (text.length() > 256) return null;
    String s =
        text.replaceAll("\\s+", "")
            .replaceAll("(?i)(\\d)h(?:ours?)?", "$1小时")
            .replaceAll("(?i)(\\d)min(?:utes?)?", "$1分钟")
            .replace("这个时间段", "这个时段");
    boolean replying = previous != null && (previous.pending || previous.minutes > 0);
    LocalDate today = LocalDate.parse(Time.format(now).substring(0, 10));
    long from = replying ? previous.from : 0;
    if (s.contains("明天")) from = Time.at(today.plusDays(1), 0, 0);
    if (replying) {
      if (previous.eventId != null && previous.version > 0) {
        Event latest = state.event(previous.eventId);
        if (latest == null || latest.version != previous.version)
          return new StudyFollowUp("这段安排已变化，请重新选择。");
      }
      if (s.matches("(取消|算了|不用了|不补了|退出)[。！!]*")) return new StudyFollowUp("已取消补排。");
      if (!previous.choices.isEmpty()) {
        Matcher m = CHOICE.matcher(s);
        if (m.find()) {
          int index = ChineseTime.number(m.group(1)) - 1;
          if (index >= previous.choices.size()) return previous;
          String amount = s.substring(m.end()).replaceFirst("^[,，。]", "");
          return answer(
              state.event(previous.choices.get(index)),
              amount.isEmpty() ? previous.report : amount,
              from,
              now);
        }
      } else if (FRACTION.matcher(s).matches()
          || s.matches(
              "(?:我|大概|约|还剩|剩下|还差|还需要|还要|还有|只学了|学了|只做了|只完成了|需要|大约|明天再补)*[零〇一二三四五六七八九十两半\\d个小时分钟刻]+[吧左右。！!]*([，,].*)?|全部.*|完全没做.*")) {
        return answer(state.event(previous.eventId), s, from, now);
      }
    }
    Matcher cue = PROGRESS.matcher(s);
    if (!cue.find()
        || (cue.group().startsWith("还")
            && (s.matches(".*[?？吗]$")
                || s.matches("(?i).*(ddl|截止|倒计时|还[剩差]下?[零一二三四五六七八九十两\\d]+[天周月]|每天).*")
                || ChineseTime.duration(s) == 0
                    && !s.contains("一半")
                    && !FRACTION.matcher(s).find()))) return null;
    String name =
        s.substring(0, cue.start())
            .replaceAll(
                "我|今天|昨天|刚刚|刚才|这个时段|这段时间|这次|这段|上个时段|上一段|现在|上午|下午|晚上|完全|一点都|帮我|请|的$|[,，。]", "");
    if (name.isEmpty() && cue.group().matches("没.*|未.*|补排")) {
      name = s.substring(cue.end()).split("[,，。！!]|还|剩下|明天|帮我|请", 2)[0];
    }
    if (name.matches("(这个|这项|这次|本次)?(学习)?(子)?任务|这部分|这一步")) name = "";
    List<Event> matches = new ArrayList<>();
    long dayStart = Time.at(today, 0, 0);
    boolean last = s.matches(".*(刚才|上一段|上个时段).*");
    for (Event e : state.events) {
      if (!eligible(e, now) || last && e.end > now) continue;
      if (s.contains("昨天") && (e.start < dayStart - 1440 || e.start >= dayStart)) continue;
      if (s.contains("今天") && e.start < dayStart) continue;
      if (!name.isEmpty()
          && !e.title.contains(name)
          && (e.origin.project == null || !e.origin.project.contains(name))) continue;
      matches.add(e);
    }
    if (matches.isEmpty()) return new StudyFollowUp("没找到对应的已开始子任务，请在任务页选择要补排的时段。");
    matches.sort(Comparator.comparingLong((Event e) -> e.start).reversed());
    Event recent = matches.get(0);
    if (matches.size() == 1 || name.isEmpty() && (last || recent.end > now || s.contains("这个时段")))
      return answer(recent, s, from, now);
    StudyFollowUp result = new StudyFollowUp("要补哪一段？回复序号即可。");
    result.pending = true;
    result.report = s;
    result.from = from;
    for (Event e : matches.subList(0, Math.min(matches.size(), 5))) {
      result.choices.add(e.id);
      result.message += "\n" + result.choices.size() + ". " + Time.format(e.start) + "  " + e.title;
    }
    return result;
  }
}
