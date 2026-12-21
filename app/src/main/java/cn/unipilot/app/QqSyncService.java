package cn.unipilot.app;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import cn.unipilot.core.Time;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** Opt-in polling of this user's paired bot. No message body or credentials in job extras. */
public final class QqSyncService extends JobService {
  static final int JOB = 7451;
  static final String CHANNEL = "qq-inbox";
  private static final AtomicBoolean running = new AtomicBoolean();
  private Future<?> job;

  private static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("qq-sync", MODE_PRIVATE);
  }

  static boolean enabled(Context c) {
    return prefs(c).getBoolean("enabled", false);
  }

  static String status(Context c) {
    return prefs(c).getString("status", "");
  }

  static void enable(Context c) throws Exception {
    Settings settings = new Settings(c);
    if (settings.get("deviceToken").isEmpty()
        || !"BOUND"
            .equals(
                new QqInboxClient(settings, Repository.get(c))
                    .status()
                    .get("status")
                    .getAsString())) throw new IllegalStateException("请先完成 QQ 双端绑定");
    JobInfo poll =
        new JobInfo.Builder(JOB, new ComponentName(c, QqSyncService.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60 * 1000L)
            .setPersisted(true)
            .build();
    if (c.getSystemService(JobScheduler.class).schedule(poll) != JobScheduler.RESULT_SUCCESS)
      throw new IllegalStateException("系统暂时不能安排后台同步，请稍后重试");
    prefs(c).edit().putBoolean("enabled", true).remove("checked").remove("status").apply();
  }

  static void disable(Context c) {
    prefs(c).edit().clear().apply();
    c.getSystemService(JobScheduler.class).cancel(JOB);
    c.getSystemService(NotificationManager.class).cancel(JOB);
  }

  static QqInboxClient.Delivery receive(Context c, boolean manual) throws Exception {
    boolean automatic = enabled(c);
    if (!automatic && !manual) return new QqInboxClient.Delivery();
    if (!running.compareAndSet(false, true)) throw new IllegalStateException("正在领取 QQ 消息，请稍后查看。");
    try {
      Repository repo = Repository.get(c);
      QqInboxClient.Delivery d =
          new QqInboxClient(new Settings(c), repo)
              .sync(
                  automatic,
                  () -> !Thread.currentThread().isInterrupted() && (!automatic || enabled(c)));
      if (automatic && enabled(c)) {
        Reminders.reconcile(c, false);
        String summary = "已安排 " + d.planned + " 条，待核对 " + (d.added - d.planned) + " 条";
        prefs(c)
            .edit()
            .putLong("checked", System.currentTimeMillis())
            .putString(
                "status",
                Time.format(Time.now())
                    + " · "
                    + (d.added == 0 ? "没有新消息" : summary)
                    + (d.retry ? "，回执稍后重试" : ""))
            .apply();
        if (d.added > 0) notifyDelivery(c, summary);
      }
      return d;
    } catch (Exception ex) {
      if (automatic && enabled(c))
        prefs(c).edit().putString("status", Time.format(Time.now()) + " · 同步未完成，请检查网络与绑定").apply();
      throw ex;
    } finally {
      running.set(false);
    }
  }

  private static void notifyDelivery(Context c, String count) {
    NotificationManager manager = c.getSystemService(NotificationManager.class);
    if (!manager.areNotificationsEnabled()) return;
    NotificationChannel channel =
        new NotificationChannel(CHANNEL, "QQ 收件结果", NotificationManager.IMPORTANCE_DEFAULT);
    channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
    manager.createNotificationChannel(channel);
    PendingIntent open =
        PendingIntent.getActivity(
            c,
            JOB,
            new Intent(c, ToolsActivity.class).putExtra("page", 1),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    Notification message =
        new Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.nav_file)
            .setContentTitle("UniPilot · QQ 收件")
            .setContentText(count + "。点此核对或撤销")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build();
    try {
      manager.notify(JOB, message);
    } catch (SecurityException denied) {
      /* The inbox still has the result. */
    }
  }

  static void foreground(Activity a, Runnable refresh) {
    if (!enabled(a)
        || running.get()
        || Math.abs(System.currentTimeMillis() - prefs(a).getLong("checked", 0)) < 5000) return;
    Context app = a.getApplicationContext();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            if (receive(app, false).added == 0 && a instanceof MainActivity) return;
          } catch (Exception ignored) {
            /* The inbox displays sync status. */
          }
          a.runOnUiThread(
              () -> {
                if (!a.isFinishing() && !a.isDestroyed()) refresh.run();
              });
        });
  }

  @Override
  public boolean onStartJob(JobParameters params) {
    if (!enabled(this)) return false;
    job =
        UniPilotApp.WORK.submit(
            () -> {
              boolean retry;
              try {
                retry = receive(this, false).retry;
              } catch (Exception unavailable) {
                retry = true;
              }
              if (!Thread.currentThread().isInterrupted())
                jobFinished(params, retry && enabled(this));
            });
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters params) {
    if (job != null) job.cancel(true);
    return enabled(this);
  }
}
