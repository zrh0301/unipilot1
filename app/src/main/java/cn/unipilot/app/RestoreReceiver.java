package cn.unipilot.app;

import android.content.*;

public class RestoreReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    String a = i.getAction();
    if (!java.util.Arrays.asList(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED")
        .contains(a)) return;
    PendingResult result = goAsync();
    UniPilotApp.IO.execute(
        () -> {
          try {
            Reminders.reconcile(c, true);
          } catch (Exception ignored) {
            /* App startup retries and reports errors. */
          } finally {
            result.finish();
          }
        });
  }
}
