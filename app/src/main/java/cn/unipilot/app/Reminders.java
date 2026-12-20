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

  static boolean mayConfirm(Alarm a) {
    return NOTIFIED.equals(a.status);
  }

  static boolean confirmSeen(Context c, String id, long version) throws Exception {
    Repository repo = Repository.get(c);
    synchronized (repo) {
      State s = repo.load();
      if (!Planner.reminderIsCurrent(s, id, version)) return false;
      for (Alarm a : s.alarms) {
        if (a.eventId.equals(id) && a.version == version && mayConfirm(a)) {
          a.status = CONFIRMED;
          a.confirmedMinute = Time.now();
          s.log("本人确认看到「" + s.reminderEvent(id).title + "」的日程提醒", a.confirmedMinute);
          repo.save(s, s.revision, true);
          c.getSystemService(NotificationManager.class).cancel(a.key(), 1);
          return true;
        }
      }
      return false;
    }
  }

  public static void createChannel(Context c) {
    NotificationChannel channel =
        new NotificationChannel(CHANNEL, "日程与出发提醒", NotificationManager.IMPORTANCE_HIGH);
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
    AlarmManager am = c.getSystemService(AlarmManager.class);
    for (Alarm a : s.alarms) {
      am.cancel(intent(c, a));
      c.getSystemService(NotificationManager.class).cancel(a.key(), 1);
    }
  }

  static boolean exactAllowed(Context c) {
    return Build.VERSION.SDK_INT < 31
        || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
  }

  private static boolean delivered(Alarm a) {
    return NOTIFIED.equals(a.status) || CONFIRMED.equals(a.status) || a.submittedMinute > 0;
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
      if (a != null && delivered(a)) continue;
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

  public static void reconcile(Context c, boolean restore) throws Exception {
    Repository repo = Repository.get(c);
    synchronized (repo) {
      State s = repo.load();
      long expected = s.revision;
      long now = Time.now();
      boolean changed = repair(s, now);
      AlarmManager am = c.getSystemService(AlarmManager.class);
      boolean exact = exactAllowed(c);
      boolean allowed = notificationsAllowed(c);
      for (Alarm a : s.alarms) {
        String old = a.status;
        if (!Planner.reminderIsCurrent(s, a.eventId, a.version)) {
          am.cancel(intent(c, a));
          c.getSystemService(NotificationManager.class).cancel(a.key(), 1);
          a.status = "已废止";
        } else if (delivered(a)) {
          continue;
        } else if (!allowed) {
          am.cancel(intent(c, a));
          a.status = "日程已保存，通知未授权或渠道关闭";
        } else if (a.at < now && s.reminderEvent(a.eventId).start <= now) {
          am.cancel(intent(c, a));
          a.status = "已过提醒时间，未补设提醒";
        } else {
          String desired = exact ? "已提交系统，触发待验证" : "已提交系统，可能延迟";
          if (restore || a.at < now || !desired.equals(a.status)) {
            try {
              long trigger = Math.max(a.at * 60000, System.currentTimeMillis() + 1000);
              PendingIntent operation = intent(c, a);
              if (exact) {
                try {
                  am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation);
                } catch (SecurityException revoked) {
                  am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation);
                  desired = "已提交系统，可能延迟";
                }
              } else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation);
              a.status = desired;
            } catch (SecurityException e) {
              a.status = "日程已保存，提醒权限不足";
            } catch (RuntimeException e) {
              a.status = "日程已保存，提醒调度失败，可重试";
            }
          }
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
    if (!Planner.reminderIsCurrent(snapshot, id, version)) return;
    Event event = snapshot.reminderEvent(id);
    String weather = "";
    for (Alarm a : snapshot.alarms)
      if (a.eventId.equals(id)
          && a.version == version
          && a.at <= Time.now()
          && event.end > Time.now()
          && notificationsAllowed(c)
          && !delivered(a)) {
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
        break;
      }
    // Never hold the repository while using the network. The current version is checked again
    // below.
    synchronized (repo) {
      State s = repo.load();
      if (!Planner.reminderIsCurrent(s, id, version)) return;
      Event e = s.reminderEvent(id);
      Alarm a = null;
      for (Alarm candidate : s.alarms)
        if (candidate.eventId.equals(id) && candidate.version == version) a = candidate;
      if (a == null || delivered(a)) return;
      if (e.end <= Time.now()) {
        a.status = "已过活动结束时间，未显示通知";
        repo.save(s, s.revision, true);
        return;
      }
      if (Time.now() < a.at) {
        reconcile(c, true);
        return;
      }
      if (!notificationsAllowed(c)) {
        a.status = "已触发回调，通知未授权";
        repo.save(s, s.revision, true);
        return;
      }
      Intent open =
          new Intent(c, MainActivity.class)
              .setData(Uri.parse("unipilot://opened/" + id + "/" + version))
              .setAction(OPEN)
              .putExtra("reminderKey", a.key())
              .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
      PendingIntent click =
          PendingIntent.getActivity(
              c, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
      Notification publicView =
          new Notification.Builder(c, CHANNEL)
              .setSmallIcon(android.R.drawable.ic_popup_reminder)
              .setContentTitle("UniPilot 提醒")
              .setContentText("打开应用查看已确认的安排")
              .build();
      Notification n =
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
              .setContentIntent(click)
              .setAutoCancel(true)
              .setOnlyAlertOnce(true)
              .setVisibility(Notification.VISIBILITY_PRIVATE)
              .setPublicVersion(publicView)
              .build();
      c.getSystemService(NotificationManager.class).notify(id + "/" + version, 1, n);
      a.status = NOTIFIED;
      a.submittedMinute = Time.now();
      repo.save(s, s.revision, true);
    }
  }
}
