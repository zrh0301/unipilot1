package cn.unipilot.app;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.gateway.GatewayServer;
import cn.unipilot.gateway.GatewayStore;
import cn.unipilot.gateway.QqSignature;
import com.google.gson.JsonObject;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowNotificationManager;

/**
 * Runs the Activity, Room and reminder integration. Only the hardware key source is substituted.
 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    shadows = {AndroidFlowTest.EphemeralKey.class, AndroidFlowTest.WeatherFixture.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class AndroidFlowTest {
  @Implements(value = Vault.class, isInAndroidSdk = false)
  public static class EphemeralKey {
    private static SecretKey temporary;

    @Implementation
    protected static synchronized SecretKey key() throws Exception {
      if (temporary == null) temporary = KeyGenerator.getInstance("AES").generateKey();
      return temporary;
    }
  }

  @Test
  public void startsRealActivityAndReadsEncryptedRoomState() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      assertNotNull(a.findViewById(R.id.inboxTab));
      assertNotNull(
          context
              .getSystemService(NotificationManager.class)
              .getNotificationChannel(Reminders.CHANNEL));
      assertNotNull(
          UniPilotApp.WORK.submit(() -> Repository.get(a).load()).get(10, TimeUnit.SECONDS));
      shadowOf(Looper.getMainLooper()).idle();
    }
  }

  private static <T> T background(Callable<T> job) throws Exception {
    return UniPilotApp.WORK.submit(job).get(15, TimeUnit.SECONDS);
  }

  private static <T extends View> List<T> all(View root, Class<T> type) {
    List<T> found = new ArrayList<>();
    if (type.isInstance(root)) found.add(type.cast(root));
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) found.addAll(all(group.getChildAt(i), type));
    }
    return found;
  }

  private static Button findButton(View root, String label) {
    for (Button b : all(root, Button.class)) if (label.contentEquals(b.getText())) return b;
    return null;
  }

  private static void until(String description, BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
    do {
      shadowOf(Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(15);
    } while (System.nanoTime() < deadline);
    AlertDialog last = ShadowAlertDialog.getLatestAlertDialog();
    fail(
        description
            + (last == null
                ? ""
                : " · " + shadowOf(last).getTitle() + " / " + shadowOf(last).getMessage()));
  }

  private final LocalDate day = Time.today().plusDays(1);
  private Context app;
  private Repository repo;
  private ShadowAlarmManager alarms;
  private ShadowNotificationManager notifications;

  @Before
  public void prepare() throws Exception {
    app = RuntimeEnvironment.getApplication();
    repo = Repository.get(app);
    alarms = shadowOf(app.getSystemService(AlarmManager.class));
    notifications = shadowOf(app.getSystemService(NotificationManager.class));
    notifications.setNotificationsEnabled(true);
    ShadowAlarmManager.setCanScheduleExactAlarms(true);
  }

  private State seed(State source) throws Exception {
    return background(
        () -> {
          State old = repo.load();
          Reminders.cancelAll(app, old);
          repo.save(source, old.revision, false);
          Reminders.reconcile(app, true);
          return repo.load();
        });
  }

  private AlertDialog openEditor(ToolsActivity a) throws Exception {
    a.findViewById(R.id.inboxTab).performClick();
    View root = a.findViewById(R.id.content);
    until("收件箱未显示草稿", () -> findButton(root, "核对事项与影响") != null);
    findButton(root, "核对事项与影响").performClick();
    shadowOf(Looper.getMainLooper()).idle();
    AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
    assertEquals("核对活动", shadowOf(editor).getTitle().toString());
    return editor;
  }

  @Test
  public void correctionThroughActivityReplacesAlarmAndRestoresOnUndo() throws Exception {
    State initial = seed(Demo.create(day));
    String id = initial.events.get(0).id;
    assertEquals(2, alarms.getScheduledAlarms().size());
    assertAlarmAt(Time.at(day, 18, 40));
    assertAlarmAt(Time.at(day, 15, 55));
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      AlertDialog editor = openEditor(a);
      View form = shadowOf(editor).getView();
      List<EditText> fields = all(form, EditText.class);
      assertEquals("宣传部例会", fields.get(0).getText().toString());
      assertEquals("东区 A201", fields.get(3).getText().toString());
      assertEquals("", fields.get(4).getText().toString());
      fields.get(4).setText("20");
      List<CheckBox> checks = all(form, CheckBox.class);
      checks.get(1).setChecked(true);
      fields.get(5).setText("10");
      assertFalse(checks.get(1).isChecked());
      checks.get(1).setChecked(true);
      editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("没有打开影响预览", () -> ShadowAlertDialog.getLatestAlertDialog() != editor);
      AlertDialog review = ShadowAlertDialog.getLatestAlertDialog();
      String summary = shadowOf(review).getMessage().toString();
      assertTrue(summary, summary.contains("17:30") && summary.contains("20:30"));
      assertEquals(1, background(() -> repo.load()).events.get(0).version);
      review.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      View body = a.findViewById(R.id.content);
      until("此次更正未保存", () -> !review.isShowing() && findButton(body, "撤销上次更正") != null);
      State changed = background(() -> repo.load());
      assertEquals(2, changed.event(id).version);
      assertEquals(2, changed.tasks.get(0).blocks.size());
      assertEquals(3, alarms.getScheduledAlarms().size());
      assertAlarmAt(Time.at(day, 17, 30));
      assertAlarmAt(Time.at(day, 15, 55));
      background(
          () -> {
            Reminders.deliver(app, id, 1);
            return null;
          });
      assertEquals(0, notifications.size());
      findButton(body, "撤销上次更正").performClick();
      shadowOf(Looper.getMainLooper()).idle();
      ShadowAlertDialog.getLatestAlertDialog()
          .getButton(AlertDialog.BUTTON_POSITIVE)
          .performClick();
      until(
          "撤销后状态未恢复",
          () -> findButton(body, "撤销上次更正") == null && findButton(body, "新增固定活动") != null);
      State restored = background(() -> repo.load());
      assertEquals(3, restored.event(id).version);
      assertEquals(1, restored.tasks.get(0).blocks.size());
      assertEquals("待处理", restored.inbox.get(0).state);
      assertEquals(2, alarms.getScheduledAlarms().size());
      assertAlarmAt(Time.at(day, 18, 40));
      assertAlarmAt(Time.at(day, 15, 55));
    }
  }

  @Test
  public void ambiguousCancellationIsNeverPrecheckedAndChangingSelectionClearsValues()
      throws Exception {
    State s = Demo.create(day);
    Event e = s.events.get(0).copy();
    e.id = "second";
    e.location = "第二报告厅";
    s.events.add(e);
    s.inbox.get(0).text = "宣传部例会取消原定地点，改在东区 A201";
    seed(s);
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      AlertDialog editor = openEditor(controller.get());
      View form = shadowOf(editor).getView();
      Spinner spinner = all(form, Spinner.class).get(0);
      assertEquals(0, spinner.getSelectedItemPosition());
      assertTrue(spinner.getItemAtPosition(3).toString().contains("第二报告厅"));
      spinner.setSelection(3);
      until("未显示原场次", () -> !all(form, EditText.class).get(0).getText().toString().isEmpty());
      assertFalse(all(form, CheckBox.class).get(0).isChecked());
      spinner.setSelection(1);
      until("新建表单沿用了原场次", () -> all(form, EditText.class).get(0).getText().toString().isEmpty());
      assertTrue(all(form, EditText.class).get(1).getText().toString().isEmpty());
      editor.dismiss();
      assertFalse(background(() -> repo.load()).event("second").cancelled);
    }
  }

  @Test
  public void deniedNotificationsRecoverWithOneAlarmOnRestore() throws Exception {
    notifications.setNotificationsEnabled(false);
    State denied = seed(Demo.create(day));
    assertEquals(0, alarms.getScheduledAlarms().size());
    assertTrue(denied.alarms.get(0).status.contains("通知未授权"));
    notifications.setNotificationsEnabled(true);
    ShadowAlarmManager.setCanScheduleExactAlarms(false);
    State retry =
        background(
            () -> {
              Reminders.reconcile(app, true);
              Reminders.reconcile(app, true);
              return repo.load();
            });
    assertEquals(2, alarms.getScheduledAlarms().size());
    assertTrue(retry.alarms.get(0).status.contains("可能延迟"));
    ShadowAlarmManager.setCanScheduleExactAlarms(true);
    background(
        () -> {
          Reminders.reconcile(app, false);
          return null;
        });
    assertEquals(2, alarms.getScheduledAlarms().size());
    assertEquals(0, alarms.peekNextScheduledAlarm().getWindowLengthMs());
  }

  private void assertAlarmAt(long minute) {
    assertTrue(
        alarms.getScheduledAlarms().stream().anyMatch(a -> a.getTriggerAtMs() == minute * 60000));
  }

  @Test
  public void upgradeRepairsOldAndMissingRemindersButKeepsMutedCoursesAndCustomLead()
      throws Exception {
    State s = new State();
    long start = Time.at(day, 9, 0);
    for (String id : new String[] {"old", "missing", "custom", "course", "done"}) {
      Event e = new Event(id, id, "", start, start + 30, 15, 0);
      e.origin = new Origin();
      e.origin.projectTask = !id.equals("course");
      e.origin.source = e.origin.projectTask ? "任务规划" : "AI课表导入";
      e.origin.lead = id.equals("custom") ? 20 : 10;
      e.done = id.equals("done");
      s.events.add(e);
      if (id.equals("old") || id.equals("custom")) s.alarms.add(new Alarm(id, 1, e.reminderAt()));
      start += 60;
    }
    State saved = seed(s);
    assertEquals(3, saved.alarms.size());
    assertEquals(3, alarms.getScheduledAlarms().size());
    assertAlarmAt(Time.at(day, 8, 55));
    assertAlarmAt(Time.at(day, 9, 55));
    assertAlarmAt(Time.at(day, 10, 25));
    background(
        () -> {
          Reminders.cancelAll(app, saved);
          Reminders.reconcile(app, true);
          return null;
        });
    assertEquals(3, alarms.getScheduledAlarms().size());
  }

  @Test
  public void permissionRecoveredBeforeStartCatchesUpOnlyOnce() throws Exception {
    State s = new State();
    long now = Time.now();
    Event e = new Event("retry", "补排", "", now + 3, now + 33, 0, 0);
    e.origin = new Origin();
    e.origin.projectTask = true;
    e.origin.beforeStart = true;
    e.origin.lead = 5;
    s.events.add(e);
    s.alarms.add(new Alarm(e.id, 1, now - 2));
    notifications.setNotificationsEnabled(false);
    seed(s);
    background(
        () -> {
          Reminders.deliver(app, e.id, 1);
          return null;
        });
    assertEquals(0, notifications.size());
    notifications.setNotificationsEnabled(true);
    background(
        () -> {
          Reminders.reconcile(app, false);
          return null;
        });
    assertEquals(1, alarms.getScheduledAlarms().size());
    assertTrue(alarms.peekNextScheduledAlarm().getTriggerAtMs() < e.start * 60000);
    background(
        () -> {
          Reminders.deliver(app, e.id, 1);
          Reminders.reconcile(app, true);
          Reminders.deliver(app, e.id, 1);
          return null;
        });
    assertEquals(1, notifications.size());
    assertTrue(Reminders.mayConfirm(background(repo::load).alarms.get(0)));
  }

  private Alarm dueAlarm(int duration) throws Exception {
    long now = Time.now();
    State s = new State();
    s.events.add(new Event("morning", "晨读", "书房", now, now + duration, 0, 0));
    s.alarms.add(new Alarm("morning", 1, now));
    seed(s);
    return background(
        () -> {
          Reminders.deliver(app, "morning", 1);
          return repo.load().alarms.get(0);
        });
  }

  @Test
  public void alarmLoopsWithOnePrivateNotificationUntilTimeout() throws Exception {
    ShadowMediaPlayer.setMediaInfoProvider(source -> new ShadowMediaPlayer.MediaInfo(4000, 0));
    List<MediaPlayer> players = new ArrayList<>();
    ShadowMediaPlayer.setCreateListener((player, shadow) -> players.add(player));
    shadowOf(app.getSystemService(AudioManager.class)).setStreamVolume(5);
    assertEquals("", RingingService.unavailable(app));
    Alarm a = dueAlarm(40);
    Notification n = notifications.getNotification(a.notificationId);
    assertEquals(Notification.CATEGORY_ALARM, n.category);
    assertEquals("停止提醒", n.actions[0].title);
    assertEquals("5 分钟后再响", n.actions[1].title);
    assertFalse(n.publicVersion.extras.toString().contains("晨读"));
    assertEquals(n.actions[0].actionIntent, n.publicVersion.actions[0].actionIntent);
    assertEquals("已请求响铃", a.deliveryNote);
    var service = Robolectric.buildService(RingingService.class).create();
    try {
      service.startCommand(0, 1);
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
      assertEquals(a.notificationId, shadowOf(service.get()).getLastForegroundNotificationId());
      assertEquals(1, notifications.size());
      assertEquals(1, players.size());
      assertTrue(players.get(0).isLooping());
      assertTrue(players.get(0).isPlaying());
      assertEquals(
          AudioAttributes.USAGE_ALARM, shadowOf(players.get(0)).getAudioAttributes().getUsage());
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(30));
      assertTrue(shadowOf(service.get()).isForegroundStopped());
      assertEquals(ShadowMediaPlayer.State.END, shadowOf(players.get(0)).getState());
      assertTrue(Reminders.mayConfirm(background(repo::load).alarms.get(0)));
    } finally {
      service.destroy();
    }
  }

  @Test
  public void stoppingWhilePlayingReleasesPlayerAndPreservesTask() throws Exception {
    ShadowMediaPlayer.setMediaInfoProvider(source -> new ShadowMediaPlayer.MediaInfo(4000, 0));
    List<MediaPlayer> players = new ArrayList<>();
    ShadowMediaPlayer.setCreateListener((player, shadow) -> players.add(player));
    shadowOf(app.getSystemService(AudioManager.class)).setStreamVolume(5);
    Alarm a = dueAlarm(30);
    var service = Robolectric.buildService(RingingService.class).create();
    try {
      service.startCommand(0, 1);
      shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
      assertTrue(players.get(0).isPlaying());
      Intent stop =
          shadowOf(
                  notifications.getNotification(a.notificationId)
                      .publicVersion
                      .actions[0]
                      .actionIntent)
              .getSavedIntent();
      assertTrue(background(() -> ReminderReceiver.respond(app, stop)));
      assertEquals(
          RingingService.class.getName(),
          shadowOf((Application) app).getNextStoppedService().getComponent().getClassName());
    } finally {
      service.destroy();
    }
    assertEquals(ShadowMediaPlayer.State.END, shadowOf(players.get(0)).getState());
    assertTrue(background(repo::load).event(a.eventId).active());
    assertTrue(alarms.getScheduledAlarms().isEmpty());
    assertEquals(0, notifications.size());
  }

  @Test
  public void settingsExposeExactPermissionAndHuaweiLockScreenHelp() throws Exception {
    ShadowAlarmManager.setCanScheduleExactAlarms(false);
    seed(new State());
    try (ActivityController<MainActivity> activity =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity screen = activity.get();
      screen.findViewById(R.id.preferencesTab).performClick();
      View preferences = screen.findViewById(R.id.preferencesContent);
      until("没有精确提醒入口", () -> findButton(preferences, "允许精确提醒") != null);
      assertTrue(containsText(preferences, "普通通知可能延迟"));
      findButton(preferences, "检查声音、锁屏与后台").performClick();
      View body = waitDialog("提醒检查").getWindow().getDecorView();
      assertTrue(containsText(body, "自启动"));
      assertTrue(containsText(body, "闹钟音量"));
      findButton(body, "日程通知渠道").performClick();
      Intent settings = shadowOf(screen).getNextStartedActivity();
      assertEquals(
          android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settings.getAction());
      assertEquals(
          Reminders.CHANNEL, settings.getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID));
    }
  }

  @Test
  public void snoozeIsDurableAndOldNotificationCannotStopNextRing() throws Exception {
    Alarm a = dueAlarm(45);
    Notification first = notifications.getNotification(a.notificationId);
    long earliest = System.currentTimeMillis() + 300000;
    Intent snooze = shadowOf(first.actions[1].actionIntent).getSavedIntent();
    assertEquals(Reminders.SNOOZE, snooze.getAction());
    assertEquals(ReminderReceiver.class.getName(), snooze.getComponent().getClassName());
    assertFalse(app.getPackageManager().getReceiverInfo(snooze.getComponent(), 0).exported);
    assertTrue(background(() -> ReminderReceiver.respond(app, snooze)));
    until("没有设好稍后提醒", () -> notifications.size() == 0);
    Alarm snoozed = background(repo::load).alarms.get(0);
    long due = snoozed.snoozeMillis;
    assertTrue(due >= earliest && due <= System.currentTimeMillis() + 300000);
    assertEquals(a.at, snoozed.at);
    assertEquals(0, snoozed.confirmedMinute);
    assertFalse(background(() -> Reminders.respond(app, a.eventId, 1, a.notificationId, true)));
    background(
        () -> {
          Reminders.cancelAll(app, repo.load());
          Reminders.reconcile(app, true);
          Reminders.deliver(app, a.eventId, 1);
          return null;
        });
    assertEquals(0, notifications.size());
    assertEquals(1, alarms.getScheduledAlarms().size());
    assertEquals(due, alarms.peekNextScheduledAlarm().getTriggerAtMs());
    assertEquals(
        due, app.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
    // The JVM wall clock is independent of Robolectric's simulated uptime.
    background(
        () -> {
          State elapsed = repo.load();
          elapsed.alarms.get(0).snoozeMillis -= 300000;
          return repo.save(elapsed, elapsed.revision, true);
        });
    Alarm again =
        background(
            () -> {
              Reminders.deliver(app, a.eventId, 1);
              Reminders.deliver(app, a.eventId, 1);
              return repo.load().alarms.get(0);
            });
    assertEquals(0, again.snoozeMillis);
    assertNotEquals(a.notificationId, again.notificationId);
    assertEquals(1, notifications.size());
    assertFalse(background(() -> Reminders.respond(app, a.eventId, 1, a.notificationId, false)));
    Intent stop =
        shadowOf(notifications.getNotification(again.notificationId).actions[0].actionIntent)
            .getSavedIntent();
    assertEquals(Reminders.STOP, stop.getAction());
    assertTrue(background(() -> ReminderReceiver.respond(app, stop)));
    until("停止按钮没有移除提醒", () -> notifications.size() == 0);
    State stopped = background(repo::load);
    assertTrue(stopped.event(a.eventId).active());
    assertTrue(stopped.alarms.get(0).confirmedMinute > 0);
    assertTrue(alarms.getScheduledAlarms().isEmpty());
  }

  @Test
  public void shortEventMissingPermissionAndSilentModeKeepSafeNotification() throws Exception {
    ShadowAlarmManager.setCanScheduleExactAlarms(false);
    Alarm a = dueAlarm(4);
    assertTrue(a.deliveryNote.contains("精确闹钟"));
    assertEquals(1, notifications.getNotification(a.notificationId).actions.length);
    assertFalse(background(() -> Reminders.respond(app, a.eventId, 1, a.notificationId, true)));
    assertTrue(background(() -> Reminders.confirmSeen(app, a.eventId, 1)));
    ShadowAlarmManager.setCanScheduleExactAlarms(true);
    RingingService.setEnabled(app, false);
    Alarm silent = dueAlarm(60);
    assertEquals("已选择普通通知", silent.deliveryNote);
    assertNull(app.getSystemService(AlarmManager.class).getNextAlarmClock());
    assertEquals(1, notifications.size());
    RingingService.setEnabled(app, true);
    shadowOf(app.getSystemService(AudioManager.class)).setStreamVolume(0);
    assertTrue(RingingService.unavailable(app).contains("音量"));
    shadowOf(app.getSystemService(AudioManager.class)).setStreamVolume(5);
  }

  @Test
  public void snoozedAlarmIsRetiredAfterRescheduling() throws Exception {
    Alarm a = dueAlarm(40);
    assertTrue(background(() -> Reminders.respond(app, a.eventId, 1, a.notificationId, true)));
    background(
        () -> {
          State s = repo.load();
          Event changed = s.event(a.eventId);
          changed.start += 60;
          changed.end += 60;
          changed.version++;
          s.alarms.add(new Alarm(a.eventId, 2, changed.start));
          repo.save(s, s.revision, false);
          Reminders.reconcile(app, true);
          Reminders.deliver(app, a.eventId, 1);
          return null;
        });
    assertEquals(0, notifications.size());
    assertEquals(1, alarms.getScheduledAlarms().size());
    assertAlarmAt(a.at + 60);
    assertFalse(background(() -> Reminders.respond(app, a.eventId, 1, a.notificationId, false)));
  }

  @Test
  public void missedMorningIsVisibleWithoutRingingOrChangingProgress() throws Exception {
    long now = Time.now();
    State s = new State();
    s.events.add(new Event("past", "上午读论文", "", now - 10, now + 15, 0, 0));
    s.alarms.add(new Alarm("past", 1, now - 15));
    seed(s);
    background(
        () -> {
          Reminders.deliver(app, "past", 1);
          return null;
        });
    assertTrue(alarms.getScheduledAlarms().isEmpty());
    assertEquals(0, notifications.size());
    try (ActivityController<MainActivity> activity =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity screen = activity.get();
      LinearLayout banner = screen.findViewById(R.id.reminderStrip);
      until("未显示未确认的日程", () -> containsText(banner, "上午读论文"));
      banner.getChildAt(0).performClick();
      AlertDialog dialog = waitDialog("今日提醒记录");
      View body = dialog.getWindow().getDecorView();
      assertTrue(containsText(body, "已过提醒时间"));
      findButton(body, "知道了").performClick();
      until("应用内确认后仍显示", () -> banner.getChildCount() == 0);
      State reviewed = background(repo::load);
      assertTrue(reviewed.event("past").active());
      assertEquals(0, reviewed.alarms.get(0).submittedMinute);
      assertTrue(reviewed.alarms.get(0).status.contains("已在应用查看"));
    }
  }

  @Test
  public void dueNotificationIsOnceOnlyAndCancellationRetiresIt() throws Exception {
    State s = new State();
    long now = Time.now();
    Event e = new Event("due", "公开测试", "测试地点", now + 5, now + 40, 5, 0);
    s.events.add(e);
    s.alarms.add(new Alarm(e.id, 1, e.departure()));
    seed(s);
    background(
        () -> {
          Reminders.deliver(app, e.id, 1);
          Reminders.deliver(app, e.id, 1);
          return null;
        });
    assertEquals(1, notifications.size());
    Notification n =
        notifications.getNotification(background(repo::load).alarms.get(0).notificationId);
    assertNotNull(n);
    assertFalse(
        n.publicVersion
            .extras
            .getCharSequence(Notification.EXTRA_TEXT)
            .toString()
            .contains("测试地点"));
    background(
        () -> {
          State current = repo.load();
          Event removed = current.event(e.id).copy();
          removed.cancelled = true;
          repo.commit(
              Planner.preview(
                  current, new Planner.Change(removed, current.revision, null), Time.now()),
              false);
          Reminders.reconcile(app, false);
          Reminders.deliver(app, e.id, 1);
          return null;
        });
    assertEquals(0, notifications.size());
    assertEquals(0, alarms.getScheduledAlarms().size());
  }

  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private static final long GATEWAY_TIME = 1800000000L;

  private static void privateMessage(int port, QqSignature signer, String id, String content)
      throws Exception {
    JsonObject author = new JsonObject(), data = new JsonObject(), payload = new JsonObject();
    author.addProperty("user_openid", "fixture-student");
    data.add("author", author);
    data.addProperty("id", id);
    data.addProperty("content", content);
    data.addProperty("message_type", 0);
    payload.addProperty("op", 0);
    payload.addProperty("t", "C2C_MESSAGE_CREATE");
    payload.add("d", data);
    String raw = payload.toString();
    HttpURLConnection c =
        (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/webhooks/qq").openConnection();
    try {
      c.setConnectTimeout(3000);
      c.setReadTimeout(3000);
      c.setRequestMethod("POST");
      c.setRequestProperty("X-Bot-Appid", "test-app");
      c.setRequestProperty("X-Signature-Timestamp", String.valueOf(GATEWAY_TIME));
      c.setRequestProperty("X-Signature-Ed25519", signer.sign(String.valueOf(GATEWAY_TIME), raw));
      c.setDoOutput(true);
      try (java.io.OutputStream out = c.getOutputStream()) {
        out.write(raw.getBytes(StandardCharsets.UTF_8));
      }
      assertEquals(200, c.getResponseCode());
    } finally {
      c.disconnect();
    }
  }

  private static boolean containsText(View root, String fragment) {
    for (TextView t : all(root, TextView.class))
      if (t.getText().toString().contains(fragment)) return true;
    return false;
  }

  @Test
  public void qqPrivateTextToActivityKeepsConflictWhenOnlyMeetingIsUpdated() throws Exception {
    State s = Demo.create(day);
    String notice = s.inbox.remove(0).text;
    seed(s);
    String eventId = s.events.get(0).id;
    QqSignature signer = new QqSignature("fixture-secret");
    GatewayStore store =
        new GatewayStore(folder.getRoot().toPath().resolve("local.bin"), new byte[32]);
    BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    try (GatewayServer server =
        new GatewayServer(
            new InetSocketAddress("127.0.0.1", 0),
            store,
            signer,
            "test-app",
            (owner, id, reply) -> replies.add(reply),
            () -> GATEWAY_TIME)) {
      server.start();
      Settings settings = new Settings(app);
      settings.set("qqUrl", "http://127.0.0.1:" + server.port());
      QqInboxClient client = new QqInboxClient(settings, repo);
      JsonObject pairing = background(client::beginPairing);
      String token = pairing.get("deviceToken").getAsString();
      privateMessage(server.port(), signer, "pair", "绑定 " + pairing.get("code").getAsString());
      String reply = replies.poll(3, TimeUnit.SECONDS);
      assertNotNull(reply);
      Matcher code = Pattern.compile("校验码 (\\d{6})").matcher(reply);
      assertTrue(code.find());
      assertEquals("WAITING_DEVICE", background(client::status).get("status").getAsString());
      background(
          () -> {
            client.confirm(code.group(1));
            return null;
          });
      assertEquals("BOUND", background(client::status).get("status").getAsString());
      privateMessage(server.port(), signer, "correction", notice);
      assertEquals(1, store.messages(token, GATEWAY_TIME).size());
      try (ActivityController<ToolsActivity> controller =
          Robolectric.buildActivity(ToolsActivity.class).setup()) {
        ToolsActivity a = controller.get();
        View body = a.findViewById(R.id.content);
        a.findViewById(R.id.inboxTab).performClick();
        until("未显示领取入口", () -> findButton(body, "领取 QQ 私聊") != null);
        findButton(body, "领取 QQ 私聊").performClick();
        until(
            "手机未显示待核对的 QQ 消息",
            () -> containsText(body, "QQ 私聊（原转发时刻未核实）") && findButton(body, "核对事项与影响") != null);
        State received = background(repo::load);
        assertEquals(1, received.inbox.size());
        assertEquals(notice, received.inbox.get(0).text);
        assertEquals("待处理", received.inbox.get(0).state);
        assertEquals(1, received.event(eventId).version);
        assertTrue(store.messages(token, GATEWAY_TIME).isEmpty());
        privateMessage(server.port(), signer, "correction", notice);
        assertEquals(0, (int) background(client::sync));
        assertEquals(1, background(repo::load).inbox.size());
        AlertDialog editor = openEditor(a);
        View form = shadowOf(editor).getView();
        all(form, EditText.class).get(4).setText("20");
        all(form, CheckBox.class).get(1).setChecked(true);
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        until("没有打开影响预览", () -> ShadowAlertDialog.getLatestAlertDialog() != editor);
        AlertDialog review = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("只更新活动", review.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
        review.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        until("未显示未解决的冲突", () -> containsText(body, "尚有 30 分钟未落实到可执行时段"));
        State changed = background(repo::load);
        assertEquals(2, changed.event(eventId).version);
        assertEquals(s.tasks.get(0).blocks, changed.tasks.get(0).blocks);
        assertNotEquals("待处理", changed.inbox.get(0).state);
        assertEquals(2, alarms.getScheduledAlarms().size());
        assertAlarmAt(Time.at(day, 15, 55));
        assertAlarmAt(Time.at(day, 17, 30));
        a.findViewById(R.id.inboxTab).performClick();
        until("收件状态未刷新", () -> containsText(body, "QQ 私聊（原转发时刻未核实）"));
        assertNull(findButton(body, "核对事项与影响"));
      }
      background(
          () -> {
            client.unbind();
            return null;
          });
      assertTrue(settings.get("deviceToken").isEmpty());
    }
  }

  @Test
  public void openingNotificationOnlyNavigatesAndSeenRequiresAnExplicitClick() throws Exception {
    State s = new State();
    long now = Time.now();
    Event e = new Event("due", "活动甲", "北校区", now + 5, now + 40, 5, 0);
    s.events.add(e);
    s.alarms.add(new Alarm(e.id, 1, e.departure()));
    seed(s);
    assertFalse(background(() -> Reminders.confirmSeen(app, e.id, 1)));
    background(
        () -> {
          Reminders.deliver(app, e.id, 1);
          return null;
        });
    Notification n =
        notifications.getNotification(background(repo::load).alarms.get(0).notificationId);
    assertNotNull(n);
    Intent open = shadowOf(n.contentIntent).getSavedIntent();
    assertEquals(Reminders.OPEN, open.getAction());
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class, open).setup()) {
      ToolsActivity a = controller.get();
      View body = a.findViewById(R.id.content);
      until("未显示明确确认入口", () -> findButton(body, "我已看到这条提醒") != null);
      a.onNewIntent(new Intent().putExtra("seenEvent", e.id).putExtra("seenVersion", 1L));
      Alarm delivered = background(repo::load).alarms.get(0);
      assertTrue(Reminders.mayConfirm(delivered));
      assertTrue(delivered.submittedMinute > 0);
      assertEquals(0, delivered.confirmedMinute);
      assertFalse(background(() -> Reminders.confirmSeen(app, e.id, 2)));
      findButton(body, "我已看到这条提醒").performClick();
      until("确认状态未显示", () -> containsText(body, "本人确认看到") && findButton(body, "我已看到这条提醒") == null);
      assertEquals(0, notifications.size());
      State confirmed = background(repo::load);
      assertTrue(confirmed.alarms.get(0).confirmedMinute >= delivered.submittedMinute);
      assertFalse(background(() -> Reminders.confirmSeen(app, e.id, 1)));
      assertEquals(confirmed.revision, background(repo::load).revision);
    }
  }

  @Test
  public void wrongDaySelectionRequiresNewTimesAndKeepsOriginalUnchanged() throws Exception {
    State s = Demo.create(day);
    s.inbox.get(0).text = "宣传部例会改至" + day.plusDays(1);
    seed(s);
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      View body = a.findViewById(R.id.content);
      until("首页没有待核对条目", () -> findButton(body, "收件箱有 1 条待核对") != null);
      findButton(body, "收件箱有 1 条待核对").performClick();
      until("收件入口无效", () -> findButton(body, "核对事项与影响") != null);
      findButton(body, "核对事项与影响").performClick();
      AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
      View form = shadowOf(editor).getView();
      Spinner selector = all(form, Spinner.class).get(0);
      assertEquals(0, selector.getSelectedItemPosition());
      selector.setSelection(2);
      until("未载入原场次", () -> "宣传部例会".contentEquals(all(form, EditText.class).get(0).getText()));
      assertTrue(all(form, EditText.class).get(1).getText().toString().isEmpty());
      assertTrue(all(form, EditText.class).get(2).getText().toString().isEmpty());
      all(form, CheckBox.class).get(1).setChecked(true);
      editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      AlertDialog warning = ShadowAlertDialog.getLatestAlertDialog();
      assertEquals("请填写完整的开始和结束时间", shadowOf(warning).getMessage().toString());
      assertEquals(1, background(repo::load).events.get(0).version);
      warning.dismiss();
      editor.dismiss();
    }
  }

  @Implements(value = Network.class, isInAndroidSdk = false)
  public static class WeatherFixture {
    static LocalDate simulated;
    static List<String> urls = new CopyOnWriteArrayList<>();
    static boolean wet = false;
    static boolean slow = false;

    @Implementation
    protected static JsonObject weather(String endpoint, boolean brief) {
      urls.add(endpoint);
      if (slow)
        try {
          Thread.sleep(4500);
        } catch (InterruptedException interrupted) {
          throw new IllegalStateException("请求已取消");
        }
      if (endpoint.contains("geocoding-api.open-meteo.com/"))
        return com.google.gson.JsonParser.parseString(
                "{\"results\":[{\"name\":\"北京\",\"admin1\":\"北京市\",\"country\":\"中国\",\"latitude\":39.904,\"longitude\":116.401}]}")
            .getAsJsonObject();
      JsonObject result = new JsonObject(), hourly = new JsonObject();
      result.addProperty("utc_offset_seconds", 28800);
      com.google.gson.JsonArray times = new com.google.gson.JsonArray(),
          rain = new com.google.gson.JsonArray(),
          risks = new com.google.gson.JsonArray(),
          codes = new com.google.gson.JsonArray();
      for (int i = 0; i < 24; i++) {
        times.add(simulated + String.format(Locale.ROOT, "T%02d:00", i));
        boolean raining = wet || i == 19;
        rain.add(raining ? 1 : 0);
        risks.add(raining ? 70 : 5);
        codes.add(raining ? 61 : 2);
      }
      hourly.add("time", times);
      hourly.add("precipitation", rain);
      hourly.add("precipitation_probability", risks);
      hourly.add("weather_code", codes);
      result.add("hourly", hourly);
      return result;
    }
  }

  private View assistant(ToolsActivity a) throws Exception {
    View root = a.findViewById(R.id.content);
    until("日程没有加载", () -> findButton(root, "新增固定活动") != null);
    a.findViewById(R.id.assistantTab).performClick();
    until("未进入助手", () -> findButton(root, "语音输入") != null);
    return root;
  }

  private void submit(View body, String message) {
    EditText field = all(body, EditText.class).get(0);
    field.setText(message);
    Button submit = findButton(body, "开始安排");
    if (submit == null) submit = findButton(body, "回答助手");
    assertNotNull(submit);
    submit.performClick();
    shadowOf(Looper.getMainLooper()).idle();
  }

  private AlertDialog waitDialog(String title) throws Exception {
    until(
        "未显示" + title,
        () -> {
          AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
          return d != null && d.isShowing() && title.contentEquals(shadowOf(d).getTitle());
        });
    return ShadowAlertDialog.getLatestAlertDialog();
  }

  @Test
  public void voiceTranscriptRequiresConfirmationAndSchedulesOnlyAfterApproval() throws Exception {
    seed(new State());
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      View body = assistant(a);
      findButton(body, "语音输入").performClick();
      AlertDialog prompt = waitDialog("用系统语音识别输入");
      prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      shadowOf(Looper.getMainLooper()).idle();
      org.robolectric.shadows.ShadowActivity.IntentForResult request =
          shadowOf(a).getNextStartedActivityForResult();
      assertNotNull("系统语音识别请求没有发出", request);
      assertEquals(
          android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH, request.intent.getAction());
      assertTrue(
          request.intent.getBooleanExtra(
              android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, false));
      Intent result =
          new Intent()
              .putStringArrayListExtra(
                  android.speech.RecognizerIntent.EXTRA_RESULTS,
                  new ArrayList<>(Collections.singletonList("明天下午三点复习高数")));
      a.onActivityResult(request.requestCode, Activity.RESULT_OK, result);
      assertEquals("明天下午三点复习高数", all(body, EditText.class).get(0).getText().toString());
      assertTrue(background(repo::load).events.isEmpty());
      findButton(body, "开始安排").performClick();
      assertTrue(containsText(body, "大约需要多久"));
      submit(body, "一小时，提前十五分钟提醒");
      findButton(body, "预览日程").performClick();
      AlertDialog preview = waitDialog("确认加入日程");
      assertTrue(shadowOf(preview).getMessage().toString().contains("14:45"));
      assertTrue(background(repo::load).alarms.isEmpty());
      preview.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(background(repo::load).events.isEmpty());
      findButton(body, "预览日程").performClick();
      waitDialog("确认加入日程").getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("确认后没有学习进度", () -> findButton(body, "已完成") != null);
      Event event = background(repo::load).events.get(0);
      assertEquals("本人语音", event.origin.source);
      assertEquals(Time.at(day, 14, 45) * 60000, alarms.peekNextScheduledAlarm().getTriggerAtMs());
      findButton(body, "已完成").performClick();
      waitDialog("确认完成这一项？").getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("未完成学习进度更新", () -> containsText(body, "复习高数 · 已完成"));
      assertTrue(background(repo::load).event(event.id).done);
      assertTrue(alarms.getScheduledAlarms().isEmpty());
    }
  }

  @Test
  public void weatherRunsOnlyAfterConsentAndUsesOnlyPublicCityCoordinates() throws Exception {
    WeatherFixture.simulated = day;
    WeatherFixture.urls.clear();
    WeatherFixture.wet = false;
    State s = new State();
    s.fixed.add(new Fixed("私人课表", new Model.Window(Time.at(day, 20, 0), Time.at(day, 20, 30))));
    seed(s);
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      View body = assistant(a);
      submit(body, "明晚跑步半小时");
      assertTrue(containsText(body, "哪个城市"));
      submit(body, "北京");
      findButton(body, "查天气并预览").performClick();
      AlertDialog consent = waitDialog("核对天气查询");
      assertTrue(WeatherFixture.urls.isEmpty());
      all(shadowOf(consent).getView(), CheckBox.class).get(0).setChecked(true);
      consent.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      AlertDialog places = waitDialog("选择预报地点");
      shadowOf(places).clickOnItem(0);
      AlertDialog preview = waitDialog("确认加入日程");
      String shown = shadowOf(preview).getMessage().toString();
      assertTrue(shown, shown.contains("20:40") && shown.contains("Open-Meteo"));
      assertEquals(2, WeatherFixture.urls.size());
      for (String url : WeatherFixture.urls) {
        assertFalse(url.contains("私人课表"));
        assertFalse(url.contains(day.toString()));
      }
      preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("户外活动未保存", () -> findButton(body, "复查天气或改期") != null);
      Event e = background(repo::load).events.get(0);
      assertEquals(Time.at(day, 20, 40), e.start);
      assertTrue(e.origin.refreshWeather);
      WeatherFixture.wet = true;
      assertTrue(WeatherClient.reminderText(e).contains("改期"));
    }
  }

  @Test
  public void importsSingleClassBeforeLabAndCommitsThreeAlarmsTogether() throws Exception {
    seed(new State());
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      View body = assistant(a);
      findButton(body, "粘贴课表文字").performClick();
      AlertDialog entry = waitDialog("核对课表原文");
      all(shadowOf(entry).getView(), EditText.class).get(0).setText("课程 " + day + " 14:00-15:00");
      entry.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      AlertDialog select = waitDialog("选择要锁定的课程");
      assertTrue(background(repo::load).fixed.isEmpty());
      select.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("课表未保存", () -> !select.isShowing());
      assertEquals(1, background(repo::load).fixed.size());
      submit(body, "软件工程实验指导书：" + day + " 21:00 前完成需求分析、系统设计和实验报告。");
      submit(body, "明天下午两点到五点都可以");
      submit(body, "90 分钟");
      findButton(body, "预览日程").performClick();
      AlertDialog preview = waitDialog("确认加入日程");
      String message = shadowOf(preview).getMessage().toString();
      assertTrue(message, message.contains("15:10") && message.contains("16:40"));
      preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("未显示进度", () -> containsText(body, "第 1 步，共 3 步"));
      assertEquals(3, alarms.getScheduledAlarms().size());
      findButton(body, "撤销上次更正").performClick();
      waitDialog("撤销上次更正").getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("未撤销全部时段", () -> findButton(body, "撤销上次更正") == null);
      State undone = background(repo::load);
      assertEquals(1, undone.fixed.size());
      assertTrue(undone.events.isEmpty());
      assertTrue(alarms.getScheduledAlarms().isEmpty());
    }
  }

  @Test
  public void weatherTimeoutNeverDropsANotification() throws Exception {
    long now = Time.now();
    State initial = new State();
    Event run = new Event("run", "跑步", "操场", now + 5, now + 40, 0, 0);
    Origin origin = run.origin = new Origin();
    origin.city = "北京";
    origin.lead = Model.DEFAULT_LEAD;
    origin.beforeStart = true;
    origin.weather = true;
    origin.refreshWeather = true;
    initial.events.add(run);
    initial.alarms.add(new Alarm(run.id, 1, now));
    seed(initial);
    WeatherFixture.slow = true;
    try {
      Future<Boolean> delivered =
          UniPilotApp.IO.submit(
              () -> {
                Reminders.deliver(app, run.id, 1);
                return true;
              });
      assertTrue(delivered.get(6, TimeUnit.SECONDS));
      Notification n =
          notifications.getNotification(background(repo::load).alarms.get(0).notificationId);
      assertNotNull(n);
      assertTrue(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("超时"));
      assertFalse(
          n.publicVersion
              .extras
              .getCharSequence(Notification.EXTRA_TEXT)
              .toString()
              .contains("操场"));
    } finally {
      WeatherFixture.slow = false;
    }
  }

  @Test
  public void changedDraftAfterPreviewCannotBeConfirmed() throws Exception {
    seed(new State());
    try (ActivityController<ToolsActivity> controller =
        Robolectric.buildActivity(ToolsActivity.class).setup()) {
      ToolsActivity a = controller.get();
      View body = assistant(a);
      submit(body, "明晚七点复习高数半小时");
      findButton(body, "预览日程").performClick();
      AlertDialog approved = waitDialog("确认加入日程");
      all(body, EditText.class).get(0).setText("改到晚上八点");
      approved.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(background(repo::load).events.isEmpty());
      assertTrue(alarms.getScheduledAlarms().isEmpty());
    }
  }

  @Test
  public void pairedQqAutomaticallyPlansAndReversesOnlyItsOwnEntries() throws Exception {
    seed(new State());
    QqSignature signer = new QqSignature("fixture-secret");
    GatewayStore store =
        new GatewayStore(folder.getRoot().toPath().resolve("auto.bin"), new byte[32]);
    BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    try (GatewayServer server =
        new GatewayServer(
            new InetSocketAddress("127.0.0.1", 0),
            store,
            signer,
            "test-app",
            (owner, id, reply) -> replies.add(reply),
            () -> GATEWAY_TIME)) {
      server.start();
      Settings settings = new Settings(app);
      settings.set("qqUrl", "http://127.0.0.1:" + server.port());
      QqInboxClient client = new QqInboxClient(settings, repo);
      JsonObject pair = background(client::beginPairing);
      String token = pair.get("deviceToken").getAsString();
      privateMessage(server.port(), signer, "pair", "绑定 " + pair.get("code").getAsString());
      Matcher challenge =
          Pattern.compile("校验码 (\\d{6})").matcher(replies.poll(3, TimeUnit.SECONDS));
      assertTrue(challenge.find());
      background(
          () -> {
            client.confirm(challenge.group(1));
            return true;
          });
      privateMessage(server.port(), signer, "meeting", day + " 14:00-15:00 班会，地点：A201");
      assertFalse(QqSyncService.enabled(app));
      assertEquals(0, background(() -> QqSyncService.receive(app, false)).added);
      assertEquals(1, store.messages(token, GATEWAY_TIME).size());
      background(
          () -> {
            QqSyncService.enable(app);
            return true;
          });
      android.app.job.JobScheduler scheduler =
          app.getSystemService(android.app.job.JobScheduler.class);
      android.app.job.JobInfo job = scheduler.getPendingJob(QqSyncService.JOB);
      assertTrue(job.isPeriodic());
      assertTrue(job.isPersisted());
      assertEquals(android.app.job.JobInfo.NETWORK_TYPE_ANY, job.getNetworkType());
      try (var main = Robolectric.buildActivity(MainActivity.class).setup()) {
        until("自动领取", () -> QqSyncService.status(app).contains("已安排 1 条"));
        State s = background(repo::load);
        assertEquals(1, s.events.size());
        assertEquals("自动安排", s.inbox.get(0).state);
        assertEquals("A201", s.events.get(0).location);
        assertTrue(store.messages(token, GATEWAY_TIME).isEmpty());
        assertFalse(alarms.getScheduledAlarms().isEmpty());
        Notification notification = notifications.getNotification(QqSyncService.JOB);
        assertNotNull(notification);
        assertFalse(notification.extras.getString(Notification.EXTRA_TEXT).contains("A201"));
      }
      privateMessage(server.port(), signer, "meeting", day + " 14:00-15:00 班会，地点：A201");
      privateMessage(server.port(), signer, "homework", "高数作业，" + day.plusDays(3) + " 21:00前提交");
      privateMessage(server.port(), signer, "change", "班会改至" + day + " 16:00-17:00");
      privateMessage(server.port(), signer, "relative", "明晚八点前提交大学物理作业");
      QqInboxClient.Delivery d = background(() -> QqSyncService.receive(app, false));
      assertEquals(3, d.added);
      assertEquals(1, d.planned);
      assertTrue(store.messages(token, GATEWAY_TIME).isEmpty());
      State received = background(repo::load);
      assertEquals(2, received.events.size());
      assertEquals(4, received.inbox.size());
      assertEquals("待处理", received.inbox.get(2).state);
      assertEquals("待处理", received.inbox.get(3).state);
      assertTrue(received.inbox.get(3).note, received.inbox.get(3).note.contains("原消息日期未知"));
      String original = received.events.get(0).id;
      try (var tools =
          Robolectric.buildActivity(
                  ToolsActivity.class, new Intent(app, ToolsActivity.class).putExtra("page", 1))
              .setup()) {
        View root = tools.get().findViewById(R.id.content);
        until("未显示撤销入口", () -> findButton(root, "撤销这条安排") != null);
        List<Button> undo = new ArrayList<>();
        for (Button b : all(root, Button.class))
          if ("撤销这条安排".contentEquals(b.getText())) undo.add(b);
        assertEquals(2, undo.size());
        undo.get(1).performClick();
        ShadowAlertDialog.getLatestAlertDialog()
            .getButton(AlertDialog.BUTTON_POSITIVE)
            .performClick();
        until("撤销后没有更新收件", () -> containsText(root, "已撤销"));
        State reverted = background(repo::load);
        assertTrue(reverted.event(original).cancelled);
        assertEquals(1, reverted.events.stream().filter(Event::active).count());
        findButton(root, "查看排期建议").performClick();
        until(
            "没有核对时间",
            () ->
                "核对安排"
                    .contentEquals(shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getTitle()));
        assertEquals(
            "选原消息日期",
            ShadowAlertDialog.getLatestAlertDialog()
                .getButton(AlertDialog.BUTTON_NEUTRAL)
                .getText()
                .toString());
        ShadowAlertDialog.getLatestAlertDialog()
            .getButton(AlertDialog.BUTTON_POSITIVE)
            .performClick();
        until("没有保存核对后的作业", () -> containsText(root, "已确认 · QQ"));
        assertEquals(2, background(repo::load).events.stream().filter(Event::active).count());
        findButton(root, "关闭自动收取与安排").performClick();
        assertFalse(QqSyncService.enabled(app));
        assertNull(scheduler.getPendingJob(QqSyncService.JOB));
      }
    } finally {
      QqSyncService.disable(app);
    }
  }
}
