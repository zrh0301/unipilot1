package cn.unipilot.app;

import android.app.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import java.util.*;

final class TaskPanel {
  private final MainActivity a;
  private final SecretaryController controller;
  private final LinearLayout panel;
  private final int muted = Color.rgb(87, 111, 98);

  TaskPanel(MainActivity activity, SecretaryController controller, LinearLayout parent) {
    a = activity;
    this.controller = controller;
    panel = parent;
  }

  void draw() {
    panel.removeAllViews();
    State state = controller.state;
    long now = Time.now();
    LinearLayout actions = new LinearLayout(a);
    panel.addView(actions);
    Button plan = a.button(actions, "主动规划任务", this::newGoal, true);
    Button imports = a.button(actions, "导入任务计划", this::importMenu, false);
    plan.setLayoutParams(new LinearLayout.LayoutParams(0, a.dp(48), 1));
    LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, a.dp(48), 1);
    right.leftMargin = a.dp(10);
    imports.setLayoutParams(right);
    if (controller.loading) {
      plan.setEnabled(false);
      imports.setEnabled(false);
      return;
    }
    List<ProjectPlanner.Todo> list = ProjectPlanner.today(state, now);
    section("今日待办", list.size());
    if (list.isEmpty()) a.text(a.card(panel), "今天接下来没有安排。", 15, muted, false);
    else {
      LinearLayout card = a.card(panel);
      for (ProjectPlanner.Todo t : list) {
        LinearLayout line = new LinearLayout(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, a.dp(4), 0, a.dp(4));
        card.addView(line);
        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        line.addView(content, new LinearLayout.LayoutParams(0, -2, 1));
        a.text(
            content,
            (t.start <= now ? "进行中  •  " : "") + Time.clock(t.start) + " – " + Time.clock(t.end),
            13,
            a.green,
            true);
        a.text(content, t.title, 16, a.ink, false);
        if (t.event != null) {
          content.setOnClickListener(v -> a.event(t.event));
          complete(line, t.event, null);
        }
      }
    }
    List<ProjectPlanner.Project> goals = ProjectPlanner.ongoing(state);
    List<Task> older = new ArrayList<>();
    for (Task t : state.tasks) if (!t.completed) older.add(t);
    older.sort(Comparator.comparingLong(t -> t.deadline));
    section("进行中的长期任务", goals.size() + older.size());
    if (goals.isEmpty() && older.isEmpty()) {
      LinearLayout box = a.card(panel);
      a.text(box, "把大任务拆成每天能做的小事", 16, a.ink, true);
      a.text(box, "试试“复习高数”或“完成操作系统实验”。填入截止时间和总用时，即可预览分日计划。", 14, muted, false);
    }
    for (ProjectPlanner.Project p : goals) {
      LinearLayout box = a.card(panel);
      a.text(box, p.title, 18, a.ink, true);
      deadline(box, p.deadline, now);
      ProgressBar progress = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
      progress.setMax(p.steps.size());
      progress.setProgress(p.done);
      box.addView(progress, new LinearLayout.LayoutParams(-1, a.dp(12)));
      a.text(
          box,
          "已完成 " + p.done + " / " + p.steps.size() + " 步  ·  剩余 " + p.remaining + " 分钟",
          14,
          muted,
          false);
      Event next = null;
      int missed = 0;
      for (Event e : p.steps)
        if (e.active()) {
          if (e.end <= now) missed++;
          else if (next == null) next = e;
        }
      if (missed > 0)
        a.text(box, missed + " 步已过原定时间，点开可补排或标记完成。", 13, Color.rgb(159, 76, 34), false);
      if (next != null)
        a.text(box, "下一步  " + Time.format(next.start) + "  " + stepName(next), 14, a.green, false);
      a.text(box, "查看子任务  ›", 14, a.green, true);
      box.setContentDescription("查看任务 " + p.title);
      box.setOnClickListener(v -> details(p));
    }
    for (Task t : older) {
      LinearLayout box = a.card(panel);
      a.text(box, t.title, 17, a.ink, true);
      deadline(box, t.deadline, now);
      a.text(
          box,
          "剩余 " + t.remainingMinutes + " 分钟  ·  已安排 " + t.blocks.size() + " 个时段",
          14,
          muted,
          false);
      a.button(box, "管理已有任务", () -> a.tools(0), false);
    }
  }

  private void deadline(LinearLayout box, long ddl, long now) {
    a.text(
        box,
        ProjectPlanner.priority(ddl, now) + "  ·  " + Time.format(ddl) + " 截止",
        13,
        ddl - now <= 1440 ? Color.rgb(161, 73, 26) : a.green,
        true);
  }

  private String stepName(Event e) {
    String prefix = e.origin.project + " · " + e.origin.order + "/" + e.origin.total + " ";
    return e.title.startsWith(prefix) ? e.title.substring(prefix.length()) : e.title;
  }

  private void section(String title, int count) {
    TextView heading = a.text(panel, title + "  " + count, 18, a.ink, true);
    heading.setPadding(0, a.dp(20), 0, 0);
  }

  private void complete(LinearLayout row, Event e, AlertDialog parent) {
    Button done =
        a.button(
            row,
            "完成",
            () -> {
              if (controller.busy) return;
              if (parent != null) parent.dismiss();
              controller.change(e, true);
            },
            false);
    done.setContentDescription("完成 " + e.title);
    done.setLayoutParams(new LinearLayout.LayoutParams(a.dp(64), a.dp(46)));
  }

  private void details(ProjectPlanner.Project p) {
    LinearLayout body = a.column();
    AlertDialog dialog = dialog("子任务 · " + p.title, body, "关闭", null);
    for (Event e : p.steps) {
      LinearLayout row = new LinearLayout(a);
      row.setGravity(Gravity.CENTER_VERTICAL);
      body.addView(row);
      LinearLayout label = new LinearLayout(a);
      label.setOrientation(LinearLayout.VERTICAL);
      label.setPadding(0, a.dp(6), 0, a.dp(6));
      row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
      a.text(label, (e.done ? "已完成  ·  " : "") + stepName(e), 16, e.done ? muted : a.ink, true);
      a.text(label, Time.format(e.start) + " – " + Time.clock(e.end), 13, muted, false);
      if (e.active()) {
        label.setOnClickListener(
            v -> {
              dialog.dismiss();
              a.event(e);
            });
        if (e.start <= Time.now()) {
          Button resume =
              a.button(
                  row,
                  "补排",
                  () -> {
                    if (controller.busy) return;
                    dialog.dismiss();
                    a.resumeTask(e);
                  },
                  false);
          resume.setContentDescription("补排 " + e.title);
          resume.setLayoutParams(new LinearLayout.LayoutParams(a.dp(64), a.dp(46)));
        }
        complete(row, e, dialog);
      }
    }
    a.text(body, "点子任务名称可编辑日程或改期。", 13, muted, false);
  }

  void importMenu() {
    new AlertDialog.Builder(a)
        .setTitle("导入任务计划")
        .setItems(
            new String[] {"选择文件", "粘贴计划"},
            (dialog, index) -> {
              if (index == 0) a.pick(ChatAttachment.PLAN);
              else rows("");
            })
        .setNegativeButton("返回", null)
        .show();
  }

  private AlertDialog dialog(String title, LinearLayout box, String back, String action) {
    ScrollView scroll = new ScrollView(a);
    scroll.addView(box);
    AlertDialog.Builder builder =
        new AlertDialog.Builder(a).setTitle(title).setView(scroll).setNegativeButton(back, null);
    if (action != null) builder.setPositiveButton(action, null);
    return builder.show();
  }

  private EditText field(LinearLayout box, String label, String hint, String value, boolean multi) {
    a.text(box, label, 13, muted, true);
    EditText input = new EditText(a);
    input.setHint(hint);
    input.setContentDescription(label);
    input.setText(value);
    input.setSingleLine(!multi);
    input.setTextSize(16);
    input.setSaveEnabled(false);
    input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    box.addView(input, new LinearLayout.LayoutParams(-1, -2));
    return input;
  }

  private String value(EditText field) {
    return field.getText().toString().trim();
  }

  private void newGoal() {
    a.planTask();
  }

  void rows(String source) {
    LinearLayout box = a.column();
    a.text(box, "每行一项，依次填写名称、截止时间和预计分钟数。逗号或制表符分隔，最多 12 项。", 14, a.ink, false);
    EditText rows =
        field(box, "任务计划", "复习高数," + Time.today().plusDays(5) + " 20:00,240", source, true);
    rows.setMinLines(4);
    rows.setMaxLines(10);
    rows.setGravity(Gravity.TOP);
    AlertDialog editor = dialog("导入任务计划", box, "取消", "预览计划");
    a.button(
        box,
        "交给助理整理非表格文字",
        () -> {
          if (!value(rows).isEmpty()) {
            editor.dismiss();
            a.reviewText("请提取以下长期任务、截止时间和总工时，生成分日计划。\n" + value(rows));
          } else rows.setError("请先填入文字");
        },
        false);
    editor
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              try {
                preview(ProjectPlanner.parseRows(value(rows)), editor);
              } catch (IllegalArgumentException ex) {
                rows.setError(ex.getMessage());
              }
            });
  }

  private void preview(List<Secretary.Item> items, AlertDialog editor) {
    Secretary.Batch plan;
    try {
      for (Secretary.Item i : items) i.profile = controller.profile;
      plan = Secretary.preview(controller.state, items, null, Collections.emptyMap(), Time.now());
    } catch (IllegalArgumentException ex) {
      new AlertDialog.Builder(a)
          .setTitle("计划需要调整")
          .setMessage(ex.getMessage())
          .setPositiveButton("返回修改", null)
          .show();
      return;
    }
    LinearLayout box = a.column();
    List<Secretary.Item> ordered = new ArrayList<>(items);
    ordered.sort(Comparator.comparingLong(i -> Time.parse(i.deadline)));
    for (Secretary.Item item : ordered) {
      a.text(box, item.title + "  ·  " + item.minutes + " 分钟", 16, a.ink, true);
      deadline(box, Time.parse(item.deadline), Time.now());
    }
    a.text(box, "已预留用餐、任务切换和课程通勤时间，每步开始前 5 分钟提醒。", 13, muted, false);
    String day = "";
    for (Event e : plan.entries()) {
      String date = Time.format(e.start).substring(0, 10);
      if (!date.equals(day)) {
        day = date;
        a.text(box, date, 15, a.green, true);
      }
      a.text(
          box, Time.clock(e.start) + " – " + Time.clock(e.end) + "  " + e.title, 15, a.ink, false);
    }
    AlertDialog review = dialog("分日计划 · " + plan.entries().size() + " 步", box, "返回修改", "确认加入日程");
    Button save = review.getButton(AlertDialog.BUTTON_POSITIVE);
    save.setOnClickListener(
        v -> {
          save.setEnabled(false);
          controller.saveProjects(
              plan,
              error -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                review.dismiss();
                if (error != null) {
                  a.toast(error);
                  controller.refresh();
                  return;
                }
                editor.dismiss();
                a.navigate(MainActivity.TASKS);
                a.toast("已加入任务和日程");
              });
        });
  }
}
