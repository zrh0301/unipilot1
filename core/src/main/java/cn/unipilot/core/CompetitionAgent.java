package cn.unipilot.core;

import java.util.*;
import java.util.regex.*;

/** Local extraction; keep distinct submission milestones separate. */
public final class CompetitionAgent {
  private CompetitionAgent() {}

  public static boolean matches(String s) {
    return Pattern.compile("竞赛|大赛|比赛|赛题|参赛|校赛|复赛|国赛|挑战杯").matcher(s).find();
  }

  public static String name(String input) {
    Matcher m = Pattern.compile("[\\p{IsHan}A-Za-z0-9]{0,24}(?:竞赛|大赛|比赛|挑战杯)").matcher(input);
    if (!m.find()) return "竞赛项目";
    return m.group().replaceFirst("^.*?(?:报名参加|参加|帮我安排|准备参加|准备|我要|我想)", "");
  }

  public static List<String> materials(String text) {
    List<String> list = new ArrayList<>();
    for (String item :
        new String[] {
          "报名表", "项目申报书", "项目计划书", "策划书", "设计文档", "项目说明书", "演示视频", "源代码", "源码", "答辩PPT", "承诺书",
          "作品压缩包"
        }) if (text.contains(item) && !(item.equals("源码") && text.contains("源代码"))) list.add(item);
    list.sort(Comparator.comparingInt(text::indexOf));
    return list;
  }

  public static List<String> milestones(String source) {
    List<String> list = new ArrayList<>();
    for (String row : source.split("[，,；;。\\r\\n]")) {
      if (!Pattern.compile("截止|报名|提交|答辩|交付|路演|初赛|复赛|决赛").matcher(row).find()) continue;
      if (!Pattern.compile("\\d+\\s*[:：月年./-]\\s*\\d+|明天|周[一二三四五六日]").matcher(row).find()) continue;
      if (row.length() <= 160 && list.size() < 12) list.add(row.trim());
    }
    return list;
  }
}
