package cn.unipilot.app;

import android.app.Dialog;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import java.time.LocalDate;
import java.util.*;

/** Scripted conversation, real scheduling. No repository, provider, or alarm manager. */
final class ShowcaseDialog {
  private final MainActivity a;
  private final Dialog dialog;
  private final LinearLayout page;
  private final ScrollView scroll;
  private final LocalDate date = LocalDate.of(2027, 1, 6);
  private final long morning = Time.at(date, 7, 30),
      evening = Time.at(date, 18, 40),
      night = Time.at(date, 21, 45);
  private final List<Item> tasks = new ArrayList<>();
  private State calendar;
  private SecretaryProfile profile;
  private Batch draft;

  static void open(MainActivity a) {
    new ShowcaseDialog(a).start();
  }

  private ShowcaseDialog(MainActivity a) {
    this.a = a;
    dialog = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
    scroll = new ScrollView(a);
    scroll.setBackgroundColor(Color.rgb(245, 246, 242));
    scroll.setFillViewport(true);
    page = a.column();
    scroll.addView(page);
    dialog.setContentView(scroll);
    scroll.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          v.setPadding(
              insets.getSystemWindowInsetLeft(),
              insets.getSystemWindowInsetTop(),
              insets.getSystemWindowInsetRight(),
              insets.getSystemWindowInsetBottom());
          return insets;
        });
  }

  private void stage(int n, long now, String title, String input, String reply) {
    page.removeAllViews();
    scroll.scrollTo(0, 0);
    LinearLayout top = new LinearLayout(a);
    top.setGravity(Gravity.CENTER_VERTICAL);
    page.addView(top);
    a.text(top, "UniPilot   /   比赛演示", 16, a.ink, true)
        .setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
    Button exit = a.button(top, "退出", dialog::dismiss, false);
    exit.setEnabled(true);
    exit.setLayoutParams(new LinearLayout.LayoutParams(a.dp(68), a.dp(48)));
    a.text(page, "模拟数据  ·  全程离线  ·  不写入个人日程或提醒", 13, a.green, false);
    LinearLayout track = new LinearLayout(a);
    page.addView(track);
    for (int i = 0; i < 7; i++) {
      View segment = new View(a);
      segment.setBackground(a.shape(i < n ? a.green : Color.rgb(216, 227, 218), 3));
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, a.dp(4), 1);
      p.setMargins(0, a.dp(12), a.dp(4), a.dp(14));
      track.addView(segment, p);
    }
    a.text(page, "周三  " + Time.clock(now) + "     ·     " + n + " / 7", 14, a.green, true);
    a.text(page, title, 24, a.ink, true);
    LinearLayout user = a.card(page);
    user.setBackground(a.shape(a.green, 16));
    a.text(user, input, 16, Color.WHITE, false);
    LinearLayout assistant = a.card(page);
    a.text(assistant, "UniPilot", 13, a.green, true);
    a.text(assistant, reply, 16, a.ink, false).setLineSpacing(a.dp(3), 1);
  }

  private void option(String label, boolean primary, Runnable onClick) {
    Button b = a.button(page, label, onClick, primary);
    b.setEnabled(true);
    b.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
    b.setMinHeight(a.dp(48));
    b.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
  }

  private String span(Event e) {
    return (Time.format(e.start).startsWith(date.toString()) ? "今天  " : "明天  ")
        + Time.clock(e.start)
        + " – "
        + Time.clock(e.end);
  }

  private void timeline(String label) {
    LinearLayout box = a.card(page);
    box.setBackground(a.shape(Color.rgb(230, 239, 228), 16));
    a.text(box, label, 13, a.green, true);
    for (Event e : draft.entries()) {
      if (draft.isShift()) a.text(box, "原定   " + span(draft.beforeShift(e.id)), 14, a.green, false);
      a.text(box, span(e) + "     " + e.title, 16, a.ink, true);
    }
  }

  private Item item(String title, int minutes) {
    Item task = new Item();
    task.title = task.id = title;
    task.minutes = minutes;
    task.localPlan = true;
    task.profile = profile;
    task.date = date.toString();
    tasks.add(task);
    return task;
  }

  private void start() {
    calendar = new State();
    calendar.fixed.add(
        new Fixed("高数课", new Model.Window(Time.at(date, 8, 0), Time.at(date, 10, 0))));
    profile = new SecretaryProfile();
    tasks.clear();
    draft = null;
    String preference = "我喜欢晚上读论文";
    String remembered = profile.remember(preference);
    item("读论文", 0);
    item("复习英语", 30).start = date + " 10:30";
    stage(
        1,
        morning,
        "还需要问你一件事",
        preference + "。今天想读篇论文，十点半再复习半小时英语。",
        remembered + "\n英语的时间定了。读论文想留多久？");
    a.text(page, "已有课程    08:00 – 10:00    高数", 14, a.green, false);
    Dialogue.Question question = Dialogue.next(tasks, morning);
    for (String option : question.options.subList(0, 2))
      option(
          option,
          option.equals("1 小时"),
          () -> {
            question.answer(option);
            propose(option);
          });
    dialog.show();
  }

  private void plan() {
    draft = Secretary.preview(calendar, tasks, null, Collections.emptyMap(), morning);
  }

  private void propose(String answer) {
    plan();
    stage(
        2,
        morning,
        "为什么这样排？",
        answer + "。别和高数课撞上。",
        "高数十点下课，留半小时再复习英语。你喜欢" + profile.preferred("读论文") + "阅读，我把论文放在那个时段。");
    timeline("待你确认");
    String drop = "英语先不学了";
    option(
        drop,
        true,
        () -> {
          Correction correction = Correction.parse(drop);
          tasks.removeIf(t -> correction.remove && correction.matches(t.title));
          plan();
          stage(3, morning, "改口只改这一项", drop + "。", "好，英语从草稿里拿掉了。读论文还在原来的时间，想给它多留一会儿吗？");
          timeline("修改后的草稿");
          String more = "多读半个小时";
          option(
              more,
              true,
              () -> {
                tasks.set(0, Correction.parse(more).apply(tasks.get(0), morning));
                plan();
                confirm(more);
              });
          option("时长不变", false, () -> confirm("时长不变"));
        });
  }

  private void confirm(String input) {
    stage(4, morning, "最后核对一遍", input + "。", "给你留了 " + tasks.get(0).minutes + " 分钟。要把这一项放进演示日程吗？");
    timeline("确认前还没有写入");
    option(
        "确认安排",
        true,
        () -> {
          calendar = draft.commit(calendar, morning);
          String busy = "临时有事到晚上八点";
          draft = Secretary.shift(calendar, profile, DayReview.restUntil(busy, evening), evening);
          stage(5, evening, "临时有事怎么办？", busy + "，帮我调整一下。", "我把阅读往后挪，时长不变。你点头之后，我才会改时间。");
          timeline("调整预览");
          option(
              "确认调整",
              true,
              () -> {
                calendar = draft.commit(calendar, evening);
                review();
              });
        });
  }

  private void review() {
    stage(6, night, "读到哪里了？", "今天复盘一下。", DayReview.summary(calendar, night, false) + "\n论文读完了吗？");
    for (String report : Arrays.asList("读论文完成了60%", "读论文还剩25%")) {
      option(
          report,
          report.contains("60"),
          () -> {
            StudyFollowUp follow = StudyFollowUp.respond(calendar, null, report, night);
            draft =
                Secretary.resume(
                    calendar,
                    follow.eventId,
                    follow.minutes,
                    Time.at(date.plusDays(1), 0, 0),
                    night,
                    profile);
            stage(
                7,
                night,
                "剩下的，明天接着读",
                report + "，明天继续。",
                "按原定 "
                    + tasks.get(0).minutes
                    + " 分钟估算，还要约 "
                    + follow.minutes
                    + " 分钟。我找了明天的空档，先给你看看。");
            timeline("补排建议");
            LinearLayout privacy = a.card(page);
            a.text(privacy, "本机脱敏示例", 13, a.green, true);
            a.text(
                privacy,
                PrivacyFilter.mask("阅读小组，联系电话 13800000000") + "\n模拟对话未发送给模型。退出后丢弃全部演示数据。",
                14,
                a.ink,
                false);
            option("重新体验", true, this::start);
            option("结束演示", false, dialog::dismiss);
          });
    }
  }
}
