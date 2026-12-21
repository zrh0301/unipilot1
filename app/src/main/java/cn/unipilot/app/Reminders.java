package cn.unipilot.app;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import java.util.*;
import java.util.concurrent.*;

public final class Reminders {
  public static final String CHANNEL = "departure-v1";

  private static final String NOTIFIED = "已触发回调并提交通知，是否看到待确认";
  private static final String CONFIRMED = "本人确认看到";
  static final String OPEN = "cn.unipilot.app.OPEN_REMINDER";

  private Reminders() {}

  static final String STOP = "cn.unipilot.app.STOP_REMINDER";
  static final String SNOOZE = "cn.unipilot.app.SNOOZE_REMINDER";
  static final String CHANGED = "cn.unipilot.app.REMINDER_CHANGED";
  static final long FIVE_MINUTES = 5 * 60000L;

  static boolean mayConfirm(Alarm a) {
    return NOTIFIED.equals(a.status) && a.snoozeMillis == 0;
  }

  private static Alarm current(State s, String id, long version) {
    if (!Planner.reminderIsCurrent(s, id, version)) return null;
    for (Alarm a : s.alarms) if (a.eventId.equals(id) && a.version == version) return a;
    return null;
  }

  private static void clear(Context c, Alarm a) {
    c.getSystemService(AlarmManager.class).cancel(intent(c, a));
    dismiss(c, a);
  }

  private static void dismiss(Context c, Alarm a) {
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    if (a.notificationId == 0) nm.cancel(a.key(), 1); // Before alarm playback was supported.
    else {
      RingingService.cancel(c, a.notificationId);
      nm.cancel(a.notificationId);
    }
  }

  static boolean confirmSeen(Context c, String id, long version) throws Exception {
    return respond(c, id, version, null, false);
  }

  static boolean respond(Context c, String id, long version, Integer notificationId, boolean snooze)
      throws Exception {
    Repository repo = Repository.get(c);
    synchronized (repo) {
      State s = repo.load();
      Alarm a = current(s, id, version);
      if (a == null
          || !mayConfirm(a)
          || (notificationId != null && a.notificationId != notificationId)) return false;
      Event e = s.reminderEvent(id);
      if (snooze) {
        long due = System.currentTimeMillis() + FIVE_MINUTES;
        if (due >= e.end * 60000 || !notificationsAllowed(c)) return false;
        a.snoozeMillis = due;
        a.status = schedule(c, a);
        if (!a.status.startsWith("已提交")) return false;
        s.log("稍后提醒「" + e.title + "」", Time.now());
      } else {
        a.status = CONFIRMED;
        a.confirmedMinute = Time.now();
        s.log("本人确认看到「" + e.title + "」的日程提醒", a.confirmedMinute);
      }
      repo.save(s, s.revision, true);
      if (!snooze) c.getSystemService(AlarmManager.class).cancel(intent(c, a));
      dismiss(c, a);
      changed(c);
      return true;
    }
  }

  static boolean missed(Alarm a, Event e) {
    return a.confirmedMinute == 0 && !mayConfirm(a) && expired(a, e);
  }

  static boolean reviewMissed(Context c, Alarm shown) throws Exception {
    Repository repo = Repository.get(c);
    synchronized (repo) {
      State s = repo.load();
      Alarm a = current(s, shown.eventId, shown.version);
      if (a == null || a.dueMillis() != shown.dueMillis() || !missed(a, s.reminderEvent(a.eventId)))
        return false;
      a.confirmedMinute = Time.now();
      a.status = "已在应用查看 · " + a.status;
      a.snoozeMillis = 0;
      repo.save(s, s.revision, true);
      clear(c, a);
      return true;
    }
  }

  private static void changed(Context c) {
    c.sendBroadcast(new Intent(CHANGED).setPackage(c.getPackageName()));
  }

  private static PendingIntent open(Context c, Alarm a) {
    Intent open =
        new Intent(c, MainActivity.class)
            .setData(Uri.parse("unipilot://opened/" + a.key()))
            .setAction(OPEN)
            .putExtra("reminderKey", a.key())
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    return PendingIntent.getActivity(
        c, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private static Notification.Action action(Context c, Alarm a, String command, String label) {
    Intent target =
        new Intent(c, ReminderReceiver.class)
            .setData(Uri.parse("unipilot://response/" + a.key() + "/" + a.notificationId))
            .setAction(command)
            .putExtra("eventId", a.eventId)
            .putExtra("version", a.version)
            .putExtra("notificationId", a.notificationId);
    return new Notification.Action.Builder(
            null, label, PendingIntent.getBroadcast(c, 0, target, PendingIntent.FLAG_IMMUTABLE))
        .build();
  }

  public static void createChannel(Context c) {
    NotificationChannel channel =
        new NotificationChannel(CHANNEL, "日程与出发提醒", NotificationManager.IMPORTANCE_HIGH);
    channel.enableVibration(true);
    channel.setVibrationPattern(new long[] {0, 400, 180, 400, 180, 600});
    channel.setDescription("经本人确认的学习、生活与出发提醒");
    channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
    c.getSystemService(NotificationManager.class).createNotificationChannel(channel);
  }

  public static boolean notificationsAllowed(Context c) {
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    NotificationChannel channel = nm.getNotificationChannel(CHANNEL);
    return nm.areNotificationsEnabled()
        && channel != null
        && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
  }

  public static PendingIntent intent(Context c, Alarm a) {
    Intent i =
        new Intent(c, ReminderReceiver.class)
            .setData(Uri.parse("unipilot://reminder/" + a.key()))
            .putExtra("eventId", a.eventId)
            .putExtra("version", a.version);
    return PendingIntent.getBroadcast(
        c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  public static void cancelAll(Context c, State s) {
    CheckInManager.cancel(c);
    for (Alarm a : s.alarms) clear(c, a);
  }

  static boolean exactAllowed(Context c) {
    return Build.VERSION.SDK_INT < 31
        || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
  }

  private static boolean delivered(Alarm a) {
    return a.snoozeMillis == 0
        && (NOTIFIED.equals(a.status)
            || CONFIRMED.equals(a.status)
            || a.submittedMinute > 0
            || a.confirmedMinute > 0);
  }

  private static boolean repair(State s, long now) {
    Map<String, Alarm> records = new HashMap<>();
    for (Alarm alarm : s.alarms) records.put(alarm.key(), alarm);
    List<Event> candidates = new ArrayList<>(s.events);
    for (Task task : s.tasks)
      if (!task.completed)
        for (Window block : task.blocks)
          if (block.start > now) candidates.add(task.blockReminder(block));
    boolean changed = false;
    for (Event e : candidates) {
      Origin o = e.origin;
      if (!e.active() || e.start <= now || o == null) continue;
      Alarm a = records.get(e.id + "/" + e.version);
      if (a != null && (delivered(a) || a.snoozeMillis > 0)) continue;
      // A course imported without alarms was explicitly muted.
      if (a == null && !o.projectTask && !e.id.startsWith("block-") && !"秘书对话".equals(o.source))
        continue;
      if (o.beforeStart == null && (o.lead == 10 || a == null && o.lead == 0)) {
        o.beforeStart = true;
        o.lead = Model.DEFAULT_LEAD;
        if (a != null) {
          a.at = e.reminderAt();
          a.status = "待调度";
        }
        changed = true;
      }
      if (a == null) {
        s.alarms.add(new Alarm(e.id, e.version, e.reminderAt()));
        changed = true;
      }
    }
    return changed;
  }

  // The app may get the first callback late (Doze, permission recovery or reboot).
  // Never sound a stale alarm hours later, including a forgotten snooze.
  private static boolean expired(Alarm a, Event e) {
    long now = System.currentTimeMillis();
    long limit = a.snoozeMillis > 0 ? a.snoozeMillis : e.start * 60000;
    return now >= e.end * 60000 || now >= limit + FIVE_MINUTES;
  }

  private static String scheduledStatus(boolean exact, boolean ring) {
    if (!exact) return "已提交系统，可能延迟";
    return ring ? "已提交系统闹钟，触发待验证" : "已提交系统，触发待验证";
  }

  private static String schedule(Context c, Alarm a) {
    AlarmManager am = c.getSystemService(AlarmManager.class);
    boolean ring = RingingService.enabled(c);
    long trigger = Math.max(a.dueMillis(), System.currentTimeMillis() + 1000);
    PendingIntent operation = intent(c, a);
    try {
      if (exactAllowed(c)) {
        try {
          if (ring)
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(trigger, open(c, a)), operation);
          else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation);
          return scheduledStatus(true, ring);
        } catch (SecurityException revoked) {
          // Permission can change between checking and registering.
        }
      }
      am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation);
      return scheduledStatus(false, ring);
    } catch (SecurityException e) {
      return "日程已保存，提醒权限不足";
    } catch (RuntimeException e) {
      return "日程已保存，提醒调度失败，可重试";
    }
  }

  public static void reconcile(Context c, boolean restore) throws Exception {
    Repository repo = Repository.get(c);
    synchronized (repo) {
      State s = repo.load();
      long expected = s.revision;
      boolean changed = repair(s, Time.now());
      boolean allowed = notificationsAllowed(c);
      String desired = scheduledStatus(exactAllowed(c), RingingService.enabled(c));
      for (Alarm a : s.alarms) {
        String old = a.status;
        if (!Planner.reminderIsCurrent(s, a.eventId, a.version)) {
          clear(c, a);
          a.status = "已废止";
        } else if (delivered(a)) {
          if (!allowed || s.reminderEvent(a.eventId).end <= Time.now()) dismiss(c, a);
        } else if (!allowed) {
          clear(c, a);
          a.status = "日程已保存，通知未授权或渠道关闭";
        } else if (expired(a, s.reminderEvent(a.eventId))) {
          clear(c, a);
          if (!old.contains("通知未授权")) a.status = "已过提醒时间，未补设提醒";
        } else if (restore || a.dueMillis() < System.currentTimeMillis() || !desired.equals(old)) {
          a.status = schedule(c, a);
        }
        if (!old.equals(a.status)) changed = true;
      }
      if (changed) repo.save(s, expected, true);
      try {
        CheckInManager.reconcile(c, s, false);
      } catch (Exception ignored) {
        /* Progress prompts must not prevent departure reminders. */
      }
    }
  }

  public static void deliver(Context c, String id, long version) throws Exception {
    Repository repo = Repository.get(c);
    State snapshot = repo.load();
    Alarm expected = current(snapshot, id, version);
    if (expected == null || delivered(expected)) return;
    Event event = snapshot.reminderEvent(id);
    String weather = "";
    if (expected.dueMillis() <= System.currentTimeMillis()
        && !expired(expected, event)
        && notificationsAllowed(c)) {
      if (event.origin != null && event.origin.weather && event.origin.refreshWeather) {
        Future<String> lookup = UniPilotApp.WORK.submit(() -> WeatherClient.reminderText(event));
        try {
          weather = lookup.get(2500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          weather = "天气复查中断，请先核实天气";
        } catch (ExecutionException | TimeoutException ex) {
          weather = "天气复查超时，请先核实天气";
        } finally {
          lookup.cancel(true);
        }
      } else weather = WeatherClient.reminderText(event);
    }
    // Recheck the exact occurrence after any network wait, while holding the repository lock.
    synchronized (repo) {
      State s = repo.load();
      Alarm a = current(s, id, version);
      if (a == null || delivered(a) || a.dueMillis() != expected.dueMillis()) return;
      Event e = s.reminderEvent(id);
      if (a.dueMillis() > System.currentTimeMillis()) {
        reconcile(c, true);
        return;
      }
      if (expired(a, e)) {
        a.status = "已过提醒时间，未显示通知";
      } else if (!notificationsAllowed(c)) {
        a.status = "已触发回调，通知未授权";
      } else {
        // Foreground playback and the actionable alert must use the same untagged id.
        // A fresh id per occurrence also rejects actions from an earlier snoozed alert.
        int next = -1;
        for (Alarm other : s.alarms) next = Math.min(next, other.notificationId - 1);
        a.notificationId = next;
        a.deliveryNote = RingingService.unavailable(c);
        Notification n = notification(c, e, a, weather);
        c.getSystemService(NotificationManager.class).notify(next, n);
        a.status = NOTIFIED;
        a.submittedMinute = Time.now();
        a.snoozeMillis = 0;
        if (a.deliveryNote.isEmpty())
          a.deliveryNote = RingingService.ring(c, next, n, e.end) ? "已请求响铃" : "系统未启动响铃，已发普通通知";
      }
      repo.save(s, s.revision, true);
      changed(c);
    }
  }

  private static Notification notification(Context c, Event e, Alarm a, String weather) {
    Notification.Action stop = action(c, a, STOP, "停止提醒");
    Notification.Action later =
        System.currentTimeMillis() + FIVE_MINUTES < e.end * 60000
            ? action(c, a, SNOOZE, a.deliveryNote.isEmpty() ? "5 分钟后再响" : "5 分钟后提醒")
            : null;
    Notification.Builder publicView =
        new Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("UniPilot 提醒")
            .setContentText("打开应用查看已确认的安排")
            .setContentIntent(open(c, a))
            .addAction(stop);
    if (later != null) publicView.addAction(later);
    Notification.Builder builder =
        new Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(
                !weather.isEmpty()
                    ? weather
                    : e.origin == null
                        ? "该准备出发了"
                        : Time.now() >= e.start ? "事项已开始" : Time.clock(e.start) + " 开始")
            .setContentText(e.title + (e.location.isEmpty() ? "" : " · " + e.location))
            .setStyle(
                new Notification.BigTextStyle()
                    .bigText(
                        e.title
                            + " · "
                            + Time.format(e.start)
                            + " "
                            + e.location
                            + (weather.isEmpty() ? "" : "\n" + weather)))
            .setContentIntent(open(c, a))
            .setOnlyAlertOnce(true)
            .setCategory(
                a.deliveryNote.isEmpty()
                    ? Notification.CATEGORY_ALARM
                    : Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setTimeoutAfter(Math.max(1, e.end * 60000 - System.currentTimeMillis()))
            .setPublicVersion(publicView.build())
            .addAction(stop);
    if (later != null) builder.addAction(later);
    if (Build.VERSION.SDK_INT >= 31)
      builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
    return builder.build();
  }
}
