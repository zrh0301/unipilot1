package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.Item;
import java.time.LocalDate;
import java.util.*;

/** Local questions are derived from the first incomplete item, never from tool calls in a reply. */
public final class Dialogue {
  private Dialogue() {}

  public static final class Question {
    private final Item item;
    private final boolean deadline;
    public final List<String> options = new ArrayList<>();
    private final LocalDate today;

    private Question(Item item, boolean deadline, long now) {
      this.item = item;
      this.deadline = deadline;
      today = LocalDate.parse(Time.format(now).substring(0, 10));
      if (deadline) {
        for (int days : new int[] {0, 1, 2}) {
          if (Time.at(today.plusDays(days), 22, 0) > now + item.minutes)
            options.add(new String[] {"今天", "明天", "后天"}[days] + " 22:00");
        }
      } else
        options.addAll(
            item.longTerm
                ? Arrays.asList("2 小时", "4 小时", "6 小时")
                : Arrays.asList("30 分钟", "1 小时", "90 分钟"));
    }

    public boolean answer(String input) {
      String s = input.replaceAll("\\s+", "").replaceFirst("[吧。！!]+$", "");
      if (deadline) {
        for (String option : options)
          if (option.replace(" ", "").equals(s)) {
            int days = s.startsWith("今天") ? 0 : s.startsWith("明天") ? 1 : 2;
            item.deadline = today.plusDays(days) + " 22:00";
            return true;
          }
        return false;
      }
      if (!s.matches("(?:大概|大约|约)?(?:半|[一二两三四五六七八九十0-9]{1,4})(?:个?小时|个半小时|分钟|刻钟)")) return false;
      int n = ChineseTime.duration(s);
      if (n <= 0 || n > (item.longTerm ? 10080 : 1440)) return false;
      item.minutes = n;
      return true;
    }
  }

  public static Question next(List<Item> pending, long now) {
    for (Item i : pending) {
      if (i.title.isEmpty()) return null;
      if (i.longTerm && i.deadline.isEmpty()) return new Question(i, true, now);
      if (i.minutes == 0) return new Question(i, false, now);
      if (i.outdoor && i.city.isEmpty()) return null;
    }
    return null;
  }

  public static String local(String input, State state, SecretaryProfile profile, long now) {
    String s = input.replaceAll("\\s+", "").replaceFirst("[吧?？。！!]+$", "");
    if (s.matches("(?:我)?(?:接下来做什么|下一项是什么|下一件事是什么|现在该做什么|接下来有什么安排|现在做什么|下一个安排是什么)")) {
      Event next = null;
      for (Event e : state.events)
        if (e.active() && e.end > now && (next == null || e.start < next.start)) next = e;
      if (next == null) return "暂时没有待办日程。要不要留一段时间给自己？";
      if (next.start <= now) return "现在是「" + next.title + "」，还剩 " + (next.end - now) + " 分钟。";
      String start = Time.format(next.start);
      return "下一项是「"
          + next.title
          + "」，"
          + (start.startsWith(Time.format(now).substring(0, 10))
              ? "今天 " + Time.clock(next.start)
              : start)
          + " 开始。"
          + (next.departure() < next.start ? "建议 " + Time.format(next.departure()) + " 出发。" : "");
    }
    if (s.matches("(今天|明天)?(?:我)?(?:什么时候有空|有空吗|有什么空档|还有空吗|还有哪些空档|空闲时间|空档)")
        || s.matches("(帮我)?(?:找空档|看看空档)")) {
      boolean tomorrow = s.startsWith("明天");
      long day =
          Time.at(
              LocalDate.parse(Time.format(now).substring(0, 10)).plusDays(tomorrow ? 1 : 0), 0, 0);
      List<Window> span =
          ProjectPlanner.studyWindows(state, Math.max(now + 1, day), day + 1440, profile);
      List<String> names = new ArrayList<>();
      for (Window gap : ScheduleRules.free(state, span, null)) {
        if (gap.minutes() < 15) continue;
        names.add(Time.clock(gap.start) + "–" + Time.clock(gap.end) + "（" + gap.minutes() + " 分钟）");
        if (names.size() == 3) break;
      }
      return (tomorrow ? "明天" : "今天")
          + (names.isEmpty()
              ? "在你的作息范围内没有 15 分钟以上的空档了。"
              : "可以考虑这些空档，已留出用餐和切换时间。\n" + String.join("\n", names));
    }
    return null;
  }

  public static String style(int tone) {
    switch (tone) {
      case 1:
        return "先给结论，一两句说清，省略寒暄。";
      case 2:
        return "温和地回应感受，再给一个能马上开始的小步骤，避免说教和诊断。";
      default:
        return "像熟悉用户的秘书一样自然说话。先回应当下需求，避免重复套话和机械复述。";
    }
  }
}
