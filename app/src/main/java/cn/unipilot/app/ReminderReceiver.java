package cn.unipilot.app;

import android.content.*;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

public class ReminderReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    PendingResult result = goAsync();
    boolean response =
        Reminders.SNOOZE.equals(i.getAction()) || Reminders.STOP.equals(i.getAction());
    (response ? UniPilotApp.WORK : UniPilotApp.IO)
        .execute(
            () -> {
              try {
                if (response) {
                  if (!respond(c, i)) report(c, "提醒已变化，请检查日程时间和通知权限。");
                } else if (CheckInManager.ACTION.equals(i.getAction())) CheckInManager.deliver(c);
                else
                  Reminders.deliver(c, i.getStringExtra("eventId"), i.getLongExtra("version", -1));
              } catch (Exception ignored) {
                if (response) report(c, "未能更新提醒，请在应用中重试。");
              } finally {
                result.finish();
              }
            });
  }

  static boolean respond(Context c, Intent i) throws Exception {
    return Reminders.respond(
        c,
        i.getStringExtra("eventId"),
        i.getLongExtra("version", -1),
        i.getIntExtra("notificationId", 0),
        Reminders.SNOOZE.equals(i.getAction()));
  }

  private static void report(Context c, String message) {
    new Handler(Looper.getMainLooper())
        .post(() -> Toast.makeText(c, message, Toast.LENGTH_LONG).show());
  }
}
