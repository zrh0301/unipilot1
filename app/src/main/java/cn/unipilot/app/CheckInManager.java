package cn.unipilot.app;

import android.app.*;
import android.content.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import com.google.gson.Gson;

/** One replaceable, inexact alarm. Recompute from fresh private state even on delayed delivery. */
final class CheckInManager {
  static final String ACTION = "cn.unipilot.app.CHECK_PROGRESS",
      OPEN = "cn.unipilot.app.OPEN_PROGRESS";
  private static final String KEY = "check-in-settings-v1", CHANNEL = "progress-v1";
  private static final int ID = 6182;

  private CheckInManager() {}

  static CheckIns load(Context c) throws Exception {
    String raw = new Settings(c).get(KEY);
    return raw.isEmpty() ? new CheckIns() : new Gson().fromJson(raw, CheckIns.class);
  }

  private static PendingIntent alarm(Context c) {
    return PendingIntent.getBroadcast(
        c,
        ID,
        new Intent(c, ReminderReceiver.class).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE);
  }

  static void cancel(Context c) {
    c.getSystemService(AlarmManager.class).cancel(alarm(c));
    c.getSystemService(NotificationManager.class).cancel(ID);
  }

  // Caller holds the repository lock, so a completion or an edit cannot race a notification.
  static void reconcile(Context c, State state, boolean deliver) throws Exception {
    CheckIns checks = load(c);
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    AlarmManager am = c.getSystemService(AlarmManager.class);
    if (!checks.enabled || !checks.notify || !nm.areNotificationsEnabled()) {
      cancel(c);
      return;
    }
    NotificationChannel channel =
        new NotificationChannel(CHANNEL, "任务进度跟进", NotificationManager.IMPORTANCE_DEFAULT);
    channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
    nm.createNotificationChannel(channel);
    if (nm.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) {
      cancel(c);
      return;
    }
    long now = Time.now();
    CheckIns.Next next = checks.next(state, now, true);
    if (checks.due(state, now) == null) nm.cancel(ID);
    if (deliver && next != null && next.at <= now) {
      PendingIntent open =
          PendingIntent.getActivity(
              c,
              ID,
              new Intent(c, MainActivity.class)
                  .setAction(OPEN)
                  .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
              PendingIntent.FLAG_IMMUTABLE);
      Notification n =
          new Notification.Builder(c, CHANNEL)
              .setSmallIcon(android.R.drawable.ic_menu_agenda)
              .setVisibility(Notification.VISIBILITY_PRIVATE)
              .setContentTitle("刚才的计划完成了吗？")
              .setContentText("点这里反馈进度，需要的话我帮你另找时间。")
              .setContentIntent(open)
              .setAutoCancel(true)
              .build();
      nm.notify(ID, n);
      checks.announced(next.event, now);
      save(c, checks);
      next = checks.next(state, now, true);
    }
    if (next == null) am.cancel(alarm(c));
    else
      am.setAndAllowWhileIdle(
          AlarmManager.RTC_WAKEUP,
          Math.max(System.currentTimeMillis() + 1000, next.at * 60000),
          alarm(c));
  }

  static void save(Context c, CheckIns checks) throws Exception {
    new Settings(c).set(KEY, new Gson().toJson(checks));
  }

  static void deliver(Context c) throws Exception {
    Repository repo = Repository.get(c);
    synchronized (repo) {
      reconcile(c, repo.load(), true);
    }
  }
}
