package cn.unipilot.app;

import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import java.util.concurrent.atomic.AtomicReference;

/** Only the latest due reminder owns audio. Each event keeps its own actionable notification. */
public final class RingingService extends Service {
  static final int DURATION_MS = 30000;
  private static final AudioAttributes ALARM =
      new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ALARM)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build();

  // Never resume playback after process death or carry event details in the service Intent.
  private record Request(int id, Notification notification, long deadline) {}

  private static final AtomicReference<Request> requested = new AtomicReference<>();
  private final Handler main = new Handler(Looper.getMainLooper());
  private Request current;
  private MediaPlayer player;
  private AudioFocusRequest focus;

  static boolean enabled(Context c) {
    return c.getSharedPreferences("reminders", MODE_PRIVATE).getBoolean("ring", true);
  }

  static void setEnabled(Context c, boolean on) {
    c.getSharedPreferences("reminders", MODE_PRIVATE).edit().putBoolean("ring", on).apply();
    if (!on) {
      requested.set(null);
      c.stopService(new Intent(c, RingingService.class));
    }
  }

  static String unavailable(Context c) {
    if (!Reminders.notificationsAllowed(c)) return "日程通知已关闭";
    if (!enabled(c)) return "已选择普通通知";
    if (!Reminders.exactAllowed(c)) return "缺少精确闹钟权限，普通通知可能延迟";
    NotificationManager manager = c.getSystemService(NotificationManager.class);
    NotificationChannel channel = manager.getNotificationChannel(Reminders.CHANNEL);
    if (channel.getImportance() < NotificationManager.IMPORTANCE_DEFAULT
        || channel.getSound() == null) return "日程通知渠道已静音";
    int filter = manager.getCurrentInterruptionFilter();
    if (filter == NotificationManager.INTERRUPTION_FILTER_NONE
        || filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) return "系统勿扰中，暂停持续响铃";
    if (c.getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_ALARM) == 0)
      return "系统闹钟音量为零";
    return "";
  }

  static boolean ring(Context c, int id, Notification notification, long end) {
    long remaining = Math.min(DURATION_MS, end * 60000 - System.currentTimeMillis());
    if (remaining <= 0 || !unavailable(c).isEmpty()) return false;
    Request request = new Request(id, notification, SystemClock.elapsedRealtime() + remaining);
    requested.set(request);
    try {
      c.startForegroundService(new Intent(c, RingingService.class));
      return true;
    } catch (RuntimeException denied) {
      requested.compareAndSet(request, null);
      return false; // The normal notification has already been posted.
    }
  }

  static void cancel(Context c, int id) {
    Request request = requested.get();
    if (request != null && request.id == id && requested.compareAndSet(request, null)) {
      c.stopService(new Intent(c, RingingService.class));
    }
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    Request next = requested.get();
    if (next == null) {
      stopSelfResult(startId);
      return START_NOT_STICKY;
    }
    if (current == next) return START_NOT_STICKY;
    if (current != null) release();
    current = next;
    try {
      startForeground(next.id, next.notification);
      long remaining = next.deadline - SystemClock.elapsedRealtime();
      if (remaining <= 0 || !unavailable(this).isEmpty()) {
        finish(next);
        return START_NOT_STICKY;
      }
      main.postDelayed(() -> finish(next), remaining);
      focus =
          new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
              .setAudioAttributes(ALARM)
              .setOnAudioFocusChangeListener(
                  change -> {
                    if (change < 0) finish(next);
                  },
                  main)
              .build();
      if (getSystemService(AudioManager.class).requestAudioFocus(focus)
          != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        finish(next);
        return START_NOT_STICKY;
      }
      player = new MediaPlayer();
      player.setAudioAttributes(ALARM);
      player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
      player.setDataSource(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM));
      player.setLooping(true);
      player.setOnErrorListener(
          (p, what, extra) -> {
            finish(next);
            return true;
          });
      player.setOnPreparedListener(
          p -> {
            if (current != next
                || requested.get() != next
                || next.deadline <= SystemClock.elapsedRealtime()) {
              finish(next);
              return;
            }
            try {
              p.start();
            } catch (IllegalStateException failure) {
              finish(next);
            }
          });
      player.prepareAsync();
    } catch (java.io.IOException | RuntimeException failure) {
      finish(next);
    }
    return START_NOT_STICKY;
  }

  private void finish(Request request) {
    if (current != request) return;
    release();
    if (requested.get() == null) stopSelf();
  }

  private void release() {
    main.removeCallbacksAndMessages(null);
    if (player != null) player.release();
    player = null;
    if (focus != null) getSystemService(AudioManager.class).abandonAudioFocusRequest(focus);
    focus = null;
    // Preserve the notification on timeout. Explicit stop/snooze must also remove the FGS entry.
    boolean cancelled = !requested.compareAndSet(current, null) && requested.get() == null;
    stopForeground(cancelled ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
    current = null;
  }

  @Override
  public void onDestroy() {
    if (current != null) release();
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
