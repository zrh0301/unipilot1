package cn.unipilot.core;

import java.util.*;

/**
 * Compact local character n-gram classifier. Only classifies topics; it cannot grant permissions.
 */
public final class IntentModel {
  public enum Kind {
    STUDY("学习"),
    COMPETITION("竞赛"),
    SOCIAL("社团与生活"),
    TRAVEL("出行与运动");
    public final String label;

    Kind(String label) {
      this.label = label;
    }
  }

  private static final String[][] EXAMPLES = {
    {
      "复习高数准备期末考试",
      "帮我排一下学习计划",
      "完成软件工程实验报告",
      "预习明天的课程",
      "交英语作业",
      "刷题写论文",
      "背单词看书读文献",
      "实验室做实验",
      "程序设计上机课",
      "专业课自习",
      "组会做科研",
      "密码学答辩",
      "上课和考试",
      "需求分析系统设计"
    },
    {
      "报名参加竞赛",
      "挑战杯提交作品",
      "创新大赛报名截止",
      "比赛项目任务",
      "准备路演答辩",
      "竞赛分工写策划书",
      "赛题分析和材料提交",
      "项目验收展示",
      "校赛国赛复赛",
      "比赛通知报名准备"
    },
    {
      "社团聚餐", "学生会例会", "同学聚会吃饭", "和朋友见面", "值班开会", "班级活动", "宣传部开会", "安排个人事务", "志愿活动", "买东西看电影",
      "约饭去食堂", "去医院复查", "寝室打扫卫生"
    },
    {
      "去操场跑步", "慢跑锻炼", "户外运动", "骑行去公园", "散步爬山", "旅游出行", "短途旅行", "坐地铁出发", "去车站赶火车", "夜跑晨跑", "打篮球踢足球",
      "室外训练", "跑五公里"
    }
  };
  private final List<Map<String, Integer>> counts = new ArrayList<>();
  private final int[] totals = new int[Kind.values().length];
  private final Set<String> vocab = new HashSet<>();
  public static final IntentModel INSTANCE = new IntentModel();

  private IntentModel() {
    for (int i = 0; i < EXAMPLES.length; i++) {
      Map<String, Integer> row = new HashMap<>();
      counts.add(row);
      for (String doc : EXAMPLES[i])
        for (String f : features(doc)) {
          row.put(f, row.getOrDefault(f, 0) + 1);
          totals[i]++;
          vocab.add(f);
        }
    }
  }

  private static Set<String> features(String s) {
    Set<String> f = new HashSet<>();
    String text = s.substring(0, Math.min(s.length(), 500)).replaceAll("[^\\p{IsHan}]", "");
    for (int i = 0; i < text.length(); i++) {
      f.add(text.substring(i, i + 1));
      if (i > 0) f.add(text.substring(i - 1, i + 1));
    }
    return f;
  }

  public Kind predict(String intent) {
    Set<String> features = features(intent);
    features.retainAll(vocab);
    if (features.isEmpty()) return Kind.SOCIAL;
    int best = 0;
    double highest = Double.NEGATIVE_INFINITY;
    for (int i = 0; i < totals.length; i++) {
      double score = 0;
      for (String f : features)
        score += Math.log((counts.get(i).getOrDefault(f, 0) + 1.0) / (totals[i] + vocab.size()));
      if (score > highest) {
        highest = score;
        best = i;
      }
    }
    return Kind.values()[best];
  }
}
