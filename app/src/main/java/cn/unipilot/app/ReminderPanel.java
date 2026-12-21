package cn.unipilot.app;

import android.app.*;
import android.content.*;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import java.util.*;

final class ReminderPanel {
  private final MainActivity app;
  private final SecretaryController controller;

  ReminderPanel(MainActivity app, SecretaryController controller) {
    this.app = app;
    this.controller = controller;
  }

  private List<Alarm> today() {
    State s = controller.state;
    long day = Time.at(Time.today(), 0, 0), tomorrow = Time.at(Time.today().plusDays(1), 0, 0);
    List<Alarm> list = new ArrayList<>();
    for (Alarm a : s.alarms) {
      if (!Planner.reminderIsCurrent(s, a.eventId, a.version)) continue;
      Event e = s.reminderEvent(a.eventId);
      if ((e.end > day && e.start < tomorrow) || (a.at >= day && a.at < tomorrow)) list.add(a);
    }
    list.sort(
        Comparator.comparingLong((Alarm a) -> Math.max(a.dueMillis(), a.submittedMinute * 60000))
            .reversed());
    return list;
  }

  void banner(LinearLayout strip, boolean home) {
    strip.removeAllViews();
    List<Alarm> due = today();
    due.removeIf(a -> a.confirmedMinute != 0);
    if (due.isEmpty()) return;
    due.removeIf(a -> a.dueMillis() > System.currentTimeMillis());
    if (due.isEmpty()) {
      if (home && RingingService.enabled(app)) {
        String problem = RingingService.unavailable(app);
        if (!problem.isEmpty())
          app.button(strip, problem + " · 去检查", () -> app.navigate(MainActivity.SETTINGS), false);
      }
      return;
    }
    Alarm first = due.get(0);
    Event e = controller.state.reminderEvent(first.eventId);
    String label = due.size() == 1 ? "提醒待查看" : due.size() + " 条提醒待查看";
    Button view =
        app.button(
            strip, label + "  ·  " + Time.clock(e.start) + " " + e.title, this::history, false);
    view.setMaxLines(1);
    view.setEllipsize(android.text.TextUtils.TruncateAt.END);
    view.setEnabled(true);
    if (Reminders.mayConfirm(first) && e.end > Time.now()) actions(strip, first, e, () -> {});
  }

  private void actions(LinearLayout parent, Alarm a, Event e, Runnable close) {
    LinearLayout row = app.actionRow(parent);
    boolean posted = Reminders.mayConfirm(a);
    app.action(
            row,
            posted && e.end > Time.now() ? "停止提醒" : "知道了",
            () -> {
              close.run();
              respond(a, false);
            },
            true)
        .setEnabled(true);
    if (posted && System.currentTimeMillis() + Reminders.FIVE_MINUTES < e.end * 60000)
      app.action(
              row,
              RingingService.unavailable(app).isEmpty() ? "5 分钟后再响" : "5 分钟后提醒",
              () -> {
                close.run();
                respond(a, true);
              },
              false)
          .setEnabled(true);
  }

  private void respond(Alarm a, boolean snooze) {
    UniPilotApp.WORK.execute(
        () -> {
          String message;
          try {
            boolean ok =
                Reminders.mayConfirm(a)
                    ? Reminders.respond(app, a.eventId, a.version, a.notificationId, snooze)
                    : Reminders.reviewMissed(app, a);
            message = ok ? snooze ? "已设为 5 分钟后再提醒" : "已确认提醒，任务进度不变" : "时间或权限已变化，请查看最新提醒";
          } catch (Exception ex) {
            message = "未能更新提醒，请重试";
          }
          String result = message;
          app.runOnUiThread(
              () -> {
                if (app.isDestroyed()) return;
                app.toast(result);
                controller.refresh();
              });
        });
  }

  private void history() {
    LinearLayout box = app.column();
    ScrollView scroll = new ScrollView(app);
    scroll.addView(box);
    AlertDialog dialog =
        new AlertDialog.Builder(app)
            .setTitle("今日提醒记录")
            .setView(scroll)
            .setPositiveButton("返回", null)
            .create();
    List<Alarm> list = today();
    app.text(
        box,
        list.isEmpty() ? "今天没有设置提醒的日程。" : "仅显示仍有效的安排。提交给系统后，手机是否响铃或亮屏仍受系统设置影响。",
        14,
        app.green,
        false);
    for (Alarm a : list) {
      Event e = controller.state.reminderEvent(a.eventId);
      LinearLayout card = app.card(box);
      app.text(card, Time.clock(e.start) + "  " + e.title, 16, app.ink, true);
      String note = "原定提醒 " + Time.clock(a.at);
      if (a.submittedMinute > 0)
        note +=
            "\n上次提交通知 "
                + Time.clock(a.submittedMinute)
                + (a.deliveryNote == null ? "" : " · " + a.deliveryNote);
      if (a.snoozeMillis != 0) note += "\n稍后提醒 " + Time.format(a.snoozeMillis / 60000);
      if (a.confirmedMinute != 0) note += "\n" + Time.clock(a.confirmedMinute) + " ";
      else note += "\n";
      app.text(card, note + a.status, 14, app.green, false);
      if (Reminders.mayConfirm(a) || Reminders.missed(a, e)) actions(card, a, e, dialog::dismiss);
    }
    dialog.show();
  }

  void settings(LinearLayout panel) {
    LinearLayout box = app.card(panel);
    app.text(box, "日程提醒", 18, app.ink, true);
    CheckBox ring = new CheckBox(app);
    ring.setText(R.string.ring_for_reminder);
    ring.setChecked(RingingService.enabled(app));
    ring.setOnCheckedChangeListener(
        (v, on) -> {
          RingingService.setEnabled(app, on);
          controller.refresh();
        });
    box.addView(ring);
    String issue = RingingService.unavailable(app);
    app.text(box, issue.isEmpty() ? "闹钟提醒已开启，可停止或推迟 5 分钟。" : issue, 14, app.green, true);
    if (!Reminders.notificationsAllowed(app))
      app.button(
          box,
          "开启日程通知",
          () ->
              launch(
                  new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                      .putExtra(Settings.EXTRA_APP_PACKAGE, app.getPackageName())),
          true);
    if (Build.VERSION.SDK_INT >= 31 && !Reminders.exactAllowed(app))
      app.button(
          box,
          "允许精确提醒",
          () ->
              launch(
                  new Intent(
                      Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                      Uri.parse("package:" + app.getPackageName()))),
          true);
    app.button(box, "今日提醒记录", this::history, false);
    app.button(box, "检查声音、锁屏与后台", this::diagnostics, false);
  }

  private void diagnostics() {
    LinearLayout box = app.column();
    AudioManager audio = app.getSystemService(AudioManager.class);
    NotificationChannel channel =
        app.getSystemService(NotificationManager.class).getNotificationChannel(Reminders.CHANNEL);
    app.text(
        box,
        "日程通知 "
            + (Reminders.notificationsAllowed(app) ? "已开启" : "已关闭")
            + "  ·  精确提醒 "
            + (Reminders.exactAllowed(app) ? "已允许" : "未允许")
            + "\n闹钟音量 "
            + audio.getStreamVolume(AudioManager.STREAM_ALARM)
            + "/"
            + audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            + "  ·  振动 "
            + (channel != null && channel.shouldVibrate() ? "已开启" : "未开启"),
        15,
        app.ink,
        true);
    app.text(box, "请允许日程与出发提醒的声音、振动、锁屏与横幅显示。静音渠道、部分勿扰模式和零闹钟音量会暂停持续响铃。", 14, app.green, false);
    app.button(
        box,
        "日程通知渠道",
        () ->
            launch(
                new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, app.getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, Reminders.CHANNEL)),
        false);
    app.button(box, "系统声音设置", () -> launch(new Intent(Settings.ACTION_SOUND_SETTINGS)), false);
    app.text(box, "华为 / 荣耀", 16, app.ink, true);
    app.text(
        box,
        "在系统设置中搜索「应用启动管理」或「启动管理」，找到 UniPilot，改为手动管理，允许自启动、关联启动和后台活动。不同版本名称可能不同。请勿强行停止应用。",
        14,
        app.green,
        false);
    app.button(
        box,
        "应用详情",
        () ->
            launch(
                new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + app.getPackageName()))),
        false);
    app.text(box, "点下方按钮后，选「新增约两分钟后提醒自测」，创建后锁屏，检查停止和稍后提醒。", 14, app.green, false);
    app.button(box, "前往提醒自测", () -> app.tools(2), true);
    ScrollView scroll = new ScrollView(app);
    scroll.addView(box);
    new AlertDialog.Builder(app)
        .setTitle("提醒检查")
        .setView(scroll)
        .setPositiveButton("返回", null)
        .show();
  }

  private void launch(Intent intent) {
    try {
      app.startActivity(intent);
    } catch (ActivityNotFoundException | SecurityException unavailable) {
      app.toast("请在手机设置中手动查找 UniPilot");
    }
  }
}
