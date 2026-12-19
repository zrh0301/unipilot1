package cn.unipilot.core;

import cn.unipilot.core.IntentModel.Kind;
import cn.unipilot.core.Model.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;

/** A turn only fills the current draft. Preview and explicit approval are separate actions. */
public final class StudyAgent {
  public enum Need {
    TITLE,
    MILESTONE,
    DEADLINE,
    WHEN,
    DURATION,
    CITY,
    READY
  }

  public String title = "",
      place = "",
      city = "",
      start = "",
      from = "",
      until = "",
      deadline = "",
      duration = "",
      steps = "",
      note = "",
      source = "本人文字",
      modelNote = "",
      inboxId,
      replaceId;
  public int lead = Model.DEFAULT_LEAD, travel;
  public List<String> milestones = new ArrayList<>();
  public String materials = "";
  public boolean outdoor, allowRegistered, model, assignment, refreshWeather;
  public LocalDate day;
  public long collected;
  public Kind kind = Kind.STUDY;

  public Need need(State local) {
    if (title.trim().isEmpty()) return Need.TITLE;
    if (milestones.size() > 1) return Need.MILESTONE;
    if (assignment && deadline.isEmpty()) return Need.DEADLINE;
    if (start.isEmpty()
        && (from.isEmpty() || until.isEmpty())
        && !(allowRegistered && !local.availability.isEmpty())) return Need.WHEN;
    if (duration.isEmpty()) return Need.DURATION;
    if (outdoor && city.isEmpty()) return Need.CITY;
    return Need.READY;
  }

  public String question(State local) {
    switch (need(local)) {
      case TITLE:
        return "想安排什么？可以说“明晚复习高数”或“跑步半小时”。";
      case MILESTONE:
        return "通知里有多个时间节点，请选本次需要准备的一个。";
      case DEADLINE:
        return "这项任务最晚什么时候完成？请给出日期和截止钟点。";
      case WHEN:
        if (day != null) return day + " 哪段时间方便？说“下午三点开始”或“晚上六点到九点都行”。";
        return "哪天、什么时候方便？可以指定开始时间，也可以给我一段空档。";
      case DURATION:
        return "大约需要多久？例如“半小时”或“90 分钟”。";
      case CITY:
        return "在哪个城市运动？只需要城市名，选好城市后再查天气。";
      default:
        return outdoor ? "信息已齐，核对后查天气并选时间。" : "信息已齐，可以预览建议。你也可以继续补充或修改。";
    }
  }

  private static String guessTitle(String input, Kind kind) {
    if (input.matches("(?s).*(?:跑步|夜跑|晨跑|慢跑|跑一跑|跑个步|跑[一二三四五六七八九十\\d]+公里).*"))
      return input.contains("跑步机") ? "跑步机训练" : "跑步";
    if (CompetitionAgent.matches(input)) return CompetitionAgent.name(input);
    if (input.contains("实验")
        && (input.contains("报告") || input.contains("指导") || input.contains("要求")))
      return input.contains("软件工程") ? "软件工程实验" : "实验作业";
    Matcher verb =
        Pattern.compile("(复习|预习|学习|背诵|整理|完成|准备|去上|参加|提交|写|阅读)([^，。！？；、\\n\\d]{1,24})")
            .matcher(input);
    if (verb.find()) {
      String title =
          verb.group()
              .replaceFirst(
                  "(约|共|大概|需要|持续|提前|明天|今天|明晚|晚上|早上|下午|上午|[一二三四五六七八九十两半]+个?小时|[一二三四五六七八九十两]+分钟|[一二三四五六七八九十两]+点).*",
                  "")
              .trim();
      if (title.length() >= 2 && !title.equals("完成")) return title;
    }
    for (String phrase :
        new String[] {
          "骑行", "散步", "爬山", "打篮球", "踢足球", "组会", "例会", "上课", "开会", "聚餐", "答辩", "自习", "英语听力", "背单词",
          "考试", "比赛报名", "交作业", "取快递", "吃饭", "看电影", "锻炼"
        }) if (input.contains(phrase)) return phrase;
    if (!TravelAgent.purpose(input).isEmpty()) return TravelAgent.purpose(input);
    String shortText =
        input
            .replaceFirst("^(请|帮我|我想|我要|安排|记一下|我打算|计划|去|一下|个)+", "")
            .split("[，,。；;\\n]", 2)[0]
            .trim();
    if (shortText.length() <= 24
        && !shortText.matches(".*(?:\\d|明晚|明天|后天|今天|今晚|星期|下周|分钟|小时|时间|几点|日程).*")) return shortText;
    return "";
  }

  public static boolean dependsOnWeather(String text) {
    return !text.matches("(?s).*(?:室内|跑步机|健身房).*")
        && text.matches(
            "(?s).*(?:跑步|晨跑|夜跑|慢跑|跑个步|跑一跑|跑[一二三四五六七八九十\\d]+公里|室外|户外|骑行|散步|爬山|下雨不|不下雨).*");
  }

  public void reply(String line, boolean live, State local, long now) {
    String input = line.trim();
    if (input.isEmpty() || input.length() > 12000)
      throw new IllegalArgumentException("请输入 1 至 12000 字的必要内容");
    if (collected == 0) collected = now;
    Need before = need(local);
    boolean first = before == Need.TITLE;
    if (first) {
      kind = IntentModel.INSTANCE.predict(input);
      if (CompetitionAgent.matches(input)) {
        kind = Kind.COMPETITION;
        materials = String.join("、", CompetitionAgent.materials(input));
        milestones = CompetitionAgent.milestones(input);
      } else if (SocialAgent.matches(input)) kind = Kind.SOCIAL;
      else if (!TravelAgent.destination(input).isEmpty()
          && !input.matches("(?s).*(?:复习|学习|实验报告|上课).*")) kind = Kind.TRAVEL;
      title = guessTitle(input, kind);
      assignment = input.matches("(?s).*(?:截止|提交前|交作业|实验报告|实验指导书|作业要求|最迟|前完成|之前完成).*");
      if (assignment && kind != Kind.COMPETITION) kind = Kind.STUDY;
      List<String> items = new ArrayList<>();
      String[] names =
          kind == Kind.COMPETITION
              ? new String[] {"报名", "选题", "原型开发", "材料提交", "路演", "答辩"}
              : new String[] {"需求分析", "系统设计", "编码实现", "实验操作", "数据分析", "结果分析", "测试验证", "实验报告"};
      for (String label : names) if (input.contains(label)) items.add(label);
      if (kind == Kind.COMPETITION && milestones.size() > 1) {
        assignment = true;
        items.clear();
      } else if (kind == Kind.COMPETITION && !materials.isEmpty() && materials.contains("、")) {
        items = new ArrayList<>(Arrays.asList(materials.split("、")));
      }
      if (items.size() > 1) {
        steps = String.join("\n", items);
        assignment = true;
      }
    }
    if (input.contains("室内") || input.contains("跑步机") || input.contains("健身房")) {
      outdoor = false;
      city = "";
      refreshWeather = false;
      if (input.contains("跑步机")) title = "跑步机训练";
      else if (title.equals("跑步")) title = "室内跑步";
    } else if (dependsOnWeather(input)) {
      outdoor = true;
      kind = Kind.TRAVEL;
    }
    if (before == Need.CITY) input = input.replaceFirst("[。，！？.!?]+$", "").trim();
    if (before == Need.CITY
        && input.matches("[\\p{IsHan}A-Za-z ]{2,30}")
        && !input.matches(".*(?:分钟|小时|室内|明天|今天|点|提前|改成|跑步).*"))
      city = input.replaceFirst("^(在|我在|城市是|地点是)", "").trim();
    Matcher cityIn =
        Pattern.compile("(?:在|位于|城市是)([\\p{IsHan}]{2,8}市)(?:[，。\\s]|跑步|运动|的|$)").matcher(input);
    if (cityIn.find()) city = cityIn.group(1);
    Matcher placeIn =
        Pattern.compile("(?:地点[为是：:]?|在)\\s*([^\\s，。；！？]{1,28}?)(?:跑步|上课|开会|复习|集合|[，。；！？]|$)")
            .matcher(input);
    if (placeIn.find() && !placeIn.group(1).contains("点") && !placeIn.group(1).contains("分钟"))
      place = placeIn.group(1);
    if (place.isEmpty()) place = TravelAgent.destination(input);
    int leadValue = ChineseTime.lead(input), walk = ChineseTime.travel(input);
    if (leadValue > 0) lead = leadValue;
    if (walk > 0) travel = walk;
    int length = ChineseTime.duration(input);
    if (length > 0) duration = String.valueOf(length);
    if (!first && input.matches("^(?:不用|不需要|无需)(?:路程|走路|通勤|出行).*")) travel = 0;
    if (before == Need.DURATION && input.matches("\\d{1,4}")) duration = input;
    LocalDate base = Instant.ofEpochSecond(now * 60).atZone(Time.ZONE).toLocalDate();
    ChineseTime.Parsed time = ChineseTime.parse(input, base, day, live);
    boolean due = input.matches("(?s).*(?:截止|最迟|之前|前完成|前提交|交作业).*") || before == Need.DEADLINE;
    boolean flexible =
        input.matches("(?s).*(?:空闲|都行|方便|有空|可用|之间|随时|灵活|都可以|任选|帮我排).*")
            || !steps.isEmpty()
            || !first && before == Need.WHEN && length == 0;
    if (input.matches("(?s).*(?:改到|改成|换到|改为).*(?:明天|后天|下周|周[一二三四五六日]|[0-9]+月).*") && !due) {
      allowRegistered = false;
      start = "";
      from = "";
      until = "";
    }
    if (time.uncertain) {
      if (due) {
        deadline = "";
        assignment = true;
      } else {
        start = "";
        from = "";
        until = "";
        allowRegistered = false;
      }
      note = "日期或钟点有歧义，请用完整日期和 24 小时制核对。";
      if (time.day != null) day = time.day;

    } else {
      if (time.day != null) day = time.day;
      if (time.times.size() == 1 && due) {
        deadline = Time.format(time.times.get(0));
        assignment = true;
        note = "";
        if (!local.availability.isEmpty() && from.isEmpty() && start.isEmpty())
          allowRegistered = true;
      } else if (time.times.size() == 1) {
        start = Time.format(time.times.get(0));
        from = "";
        until = "";
        allowRegistered = false;
        note = "";
      } else if (time.times.size() == 2) {
        long a = time.times.get(0), b = time.times.get(1);
        if (flexible || length > 0 && b - a > length) {
          from = Time.format(a);
          until = Time.format(b);
          start = "";
          allowRegistered = false;
        } else {
          start = Time.format(a);
          duration = String.valueOf(b - a);
          from = "";
          until = "";
        }
        note = "";
      } else if (time.suggestedRange() != null && !due) {
        Window w = time.suggestedRange();
        from = Time.format(w.start);
        until = Time.format(w.end);
        start = "";
        allowRegistered = false;
        note = "按常用时段给出了可调整的范围，请核对是否方便。";
      } else if ((time.explicitDate || input.matches(".*(?:明天|今天|后天|下周).*")) && !first && !due) {
        start = "";
        from = "";
        until = "";
        allowRegistered = false;
      }
    }
    if (first
        && live
        && time.day == null
        && !time.uncertain
        && start.isEmpty()
        && from.isEmpty()
        && !local.availability.isEmpty()
        && (outdoor || input.matches("(?s).*(?:找时间|找个时间|找空|有空|帮我排|随时|抽空|灵活|时间不限).*"))) {
      for (Window w : local.availability)
        if (w.end > now + lead && w.start < now + 7 * 1440) {
          allowRegistered = true;
          break;
        }
    }
    if (input.contains("已登记") || input.contains("已录入")) {
      allowRegistered = true;
      from = "";
      until = "";
      start = "";
    }
  }

  public void selectMilestone(int index, State local, long now) {
    String choice = milestones.get(index);
    String project = title;
    milestones.clear();
    deadline = "";
    start = "";
    from = "";
    until = "";
    steps = "";
    day = null;
    allowRegistered = false;
    title =
        project
            + " · "
            + (choice.contains("报名")
                ? "报名"
                : choice.contains("答辩") ? "答辩" : choice.contains("提交") ? "材料提交" : "阶段准备");
    assignment = true;
    if (choice.contains("提交") && materials.contains("、")) steps = materials.replace("、", "\n");
    reply(choice, false, local, now);
  }

  public StudyPlanner.Request asRequest(State local) {
    if (need(local) != Need.READY) throw new IllegalArgumentException(question(local));
    StudyPlanner.Request r = new StudyPlanner.Request();
    r.title = title.trim();
    r.place = place.trim();
    r.city = city.trim();
    r.source = source;
    r.collected = collected;
    r.duration = Integer.parseInt(duration.trim());
    r.usedModel = model;
    r.outdoor = outdoor;
    r.refreshWeather = refreshWeather;
    r.lead = lead;
    r.travel = travel;
    r.agent = kind.label;
    r.inboxId = inboxId;
    r.replaceId = replaceId;
    if (!deadline.trim().isEmpty()) r.deadline = Time.parse(deadline);
    if (!start.trim().isEmpty()) {
      if (!from.isEmpty() || !until.isEmpty())
        throw new IllegalArgumentException("请在固定开始和可用时段中选一种");
      r.fixedStart = Time.parse(start);
    } else if (!from.isEmpty() || !until.isEmpty())
      r.window = new Window(Time.parse(from), Time.parse(until));
    else if (allowRegistered) r.useRegistered = true;
    else throw new IllegalArgumentException("请明确可用时间");
    for (String step : steps.split("[\\n、；;]"))
      if (!step.trim().isEmpty()) r.steps.add(step.trim());
    r.evidence =
        (materials.isEmpty() ? "" : "需核对材料 " + materials + "\n")
            + source
            + " · "
            + (model ? "参考模型候选，本人核对" : "本人核对");
    return r;
  }
}
