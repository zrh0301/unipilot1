package cn.unipilot.app;

import android.content.*;

public class ReminderReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    PendingResult result = goAsync();
    UniPilotApp.IO.execute(
        () -> {
          try {
            Reminders.deliver(c, i.getStringExtra("eventId"), i.getLongExtra("version", -1));
          } catch (Exception ignored) {
            /* Never log private state. The app reports persisted scheduling state. */
          } finally {
            result.finish();
          }
        });
  }
}
