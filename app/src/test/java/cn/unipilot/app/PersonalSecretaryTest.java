package cn.unipilot.app;

import static cn.unipilot.app.SecretaryChatTest.*;
import static org.junit.Assert.*;

import android.content.*;
import cn.unipilot.core.*;
import com.google.gson.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    shadows = {AndroidFlowTest.EphemeralKey.class, SecretaryChatTest.ModelTransport.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class PersonalSecretaryTest {
  Context context;

  @Before
  public void before() throws Exception {
    new SecretaryChatTest().setup();
    context = RuntimeEnvironment.getApplication();
  }

  SecretaryController load() throws Exception {
    SecretaryController c = new SecretaryController(context);
    until("载入", () -> !c.loading);
    return c;
  }

  void tell(SecretaryController c, String message) throws Exception {
    c.send(message);
    until("等待" + message, () -> !c.busy);
  }

  @Test
  public void profilePersistsAcrossClearAndNeverGoesToTheModel() throws Exception {
    SecretaryController c = load();
    tell(c, "记住，我喜欢晚上读论文");
    tell(c, "记住，目标是参加竞赛");
    tell(c, "你记得什么？");
    assertTrue(c.profile.describe().contains("参加竞赛"));
    assertTrue(ModelTransport.requests.isEmpty());
    assertFalse(SecretaryCloud.body("test", c.memory, Time.now()).toString().contains("参加竞赛"));
    c.clear();
    UniPilotApp.IO.submit(() -> {}).get();
    SecretaryController next = load();
    assertEquals("晚上", next.profile.preferred("读论文"));
    assertTrue(next.memory.messages.isEmpty());
    tell(next, "忘记读论文");
    assertEquals("", load().profile.preferred("读论文"));
  }

  @Test
  public void phoneCheckInIsOptInAndDoesNotRepeatAfterDismiss() throws Exception {
    long now = Time.now();
    Model.Event e = new Model.Event("past", "读论文", "", now - 65, now - 5, 0, 0);
    e.origin = new Model.Origin();
    e.origin.source = "秘书对话";
    e.origin.group = "read";
    int minute = nowMinute(now);
    background(
        () -> {
          Repository repo = Repository.get(context);
          Model.State s = repo.load();
          s.events.add(e);
          repo.save(s, s.revision, false);
          CheckIns checks = new CheckIns();
          checks.quietStart = (minute + 45) % 1440;
          checks.quietEnd = (minute + 90) % 1440;
          CheckInManager.save(context, checks);
          return null;
        });
    SecretaryController c = load();
    assertEquals("past", c.checkIn().id);
    c.updateChecks(t -> t.notify = true);
    until("启用跟进", () -> !c.busy);
    background(
        () -> {
          CheckInManager.deliver(context);
          CheckInManager.deliver(context);
          return null;
        });
    android.app.NotificationManager nm =
        context.getSystemService(android.app.NotificationManager.class);
    assertEquals(1, nm.getActiveNotifications().length);
    assertNull(background(() -> CheckInManager.load(context)).next(c.state, now, true));
    tell(c, "不用跟进");
    assertNull(load().checkIn());
    assertEquals(0, nm.getActiveNotifications().length);
    assertTrue(ModelTransport.requests.isEmpty());
  }

  private int nowMinute(long now) {
    return SecretaryProfile.minute(Time.clock(now));
  }

  static String task(String id, String title, int startHour) {
    String date = Time.today().plusDays(1).toString();
    return "{\"id\":\""
        + id
        + "\",\"title\":\""
        + title
        + "\",\"date\":\""
        + date
        + "\",\"start\":\""
        + date
        + " "
        + startHour
        + ":00\",\"minutes\":60}";
  }

  static void answer(String... tasks) {
    ModelTransport.replies.add(
        "{\"reply\":\"我给你留了这些时间，看看合适吗？\",\"intent\":\"schedule\",\"tasks\":["
            + String.join(",", tasks)
            + "]}");
  }

  @Test
  public void conversationShowsCompactEditableCardAndAcceptsChanges() throws Exception {
    answer(task("a", "读论文", 14));
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      android.view.View root = a.findViewById(android.R.id.content);
      until("快捷入口", () -> button(root, "今日简报") != null);
      android.widget.EditText input = a.findViewById(R.id.composer);
      input.setText("帮我安排读论文");
      a.findViewById(R.id.sendMessage).performClick();
      until("时间卡片", () -> button(root, "编辑时间与详情") != null);
      assertTrue(contains(root, "14:00 – 15:00"));
      assertEquals(android.view.View.GONE, all(root, ScheduleForm.class).get(0).getVisibility());
      button(root, "编辑时间与详情").performClick();
      ScheduleForm form = all(root, ScheduleForm.class).get(0);
      assertEquals(android.view.View.VISIBLE, form.getVisibility());
      all(form, android.widget.EditText.class).get(0).setText("精读论文");
      button(root, "收起修改").performClick();
      assertNotNull(button(root, "就这样安排"));
      assertTrue(
          all(root, android.widget.TextView.class).stream()
              .anyMatch(
                  v ->
                      !(v instanceof android.widget.EditText)
                          && "精读论文".contentEquals(v.getText())));
    }
  }

  @Test
  public void stoppingDiscardsLateResponsesAndOmitsTheTurnFromFutureUploads() throws Exception {
    SecretaryController c = load();
    answer(task("a", "读论文", 14));
    c.send("准备开题");
    assertTrue(c.canStop());
    c.stopWaiting();
    assertFalse(c.busy);
    assertNull(c.batch);
    assertFalse(SecretaryCloud.body("test", c.memory, Time.now()).toString().contains("准备开题"));
  }

  @Test
  public void changeOneTaskAtATimeThenUndoAndMoveTheSavedEntry() throws Exception {
    SecretaryController c = load();
    answer(task("eng", "复习英语", 16), task("paper", "写论文", 14));
    tell(c, "明天安排写论文和英语");
    assertEquals(2, c.review.size());
    tell(c, "英语先不学了");
    assertEquals(1, c.review.size());
    assertEquals("写论文", c.review.get(0).read().title);
    tell(c, "那就多写半个小时");
    assertEquals(90, c.memory.pending.get(0).minutes);
    tell(c, "算了，恢复刚才那个");
    assertEquals(1, c.memory.pending.size());
    assertEquals(60, c.memory.pending.get(0).minutes);
    assertTrue(c.state.events.isEmpty());
    tell(c, "就这样安排");
    assertEquals(1, c.state.events.size());
    Model.Event original = c.state.events.get(0).copy();
    tell(c, "刚才那个推迟半小时");
    assertNotNull(c.batch.originalEdit());
    assertEquals(original.start, c.state.event(original.id).start);
    assertEquals(original.start + 30, c.review.get(0).read().start);
    tell(c, "确认");
    assertEquals(original.start, c.state.event(original.id).start);
    c.commit();
    until("改期", () -> !c.busy);
    assertEquals(1, c.state.events.size());
    assertEquals(original.start + 30, c.state.event(original.id).start);
    assertEquals(original.version + 1, c.state.event(original.id).version);
    tell(c, "撤销上一步");
    assertTrue(c.changes.choices.containsKey("确认撤销这次保存"));
    assertEquals(original.start + 30, c.state.event(original.id).start);
    c.changes.choose("确认撤销这次保存");
    until("撤销保存", () -> !c.busy);
    assertEquals(original.start, c.state.event(original.id).start);
    assertEquals(1, ModelTransport.requests.size());
    assertFalse(SecretaryCloud.body("test", c.memory, Time.now()).toString().contains("复习英语"));
  }

  @Test
  public void ambiguousReferencesAskAndRememberTheSelectionIncludingManualChanges()
      throws Exception {
    SecretaryController c = load();
    answer(task("evening", "复习英语", 16), task("afternoon", "复习英语", 14));
    tell(c, "两段英语");
    assertEquals(2, c.review.size());
    c.review.get(0).values.put(ScheduleForm.LOCATION, "自习室");
    tell(c, "英语改成45分钟，其他不变");
    assertEquals(2, c.changes.choices.size());
    assertEquals(60, c.memory.pending.get(1).minutes);
    tell(c, "第一个");
    assertEquals(45, c.memory.pending.get(1).minutes);
    assertEquals("自习室", c.review.get(0).read().location);
    assertEquals(60, c.memory.pending.get(0).minutes);
    tell(c, "那个往后挪一下");
    assertEquals(3, c.changes.choices.size());
    c.changes.choose("15 分钟");
    until("挪动", () -> !c.busy);
    assertEquals("14:15", Time.clock(c.review.get(0).read().start));
    assertEquals("16:00", Time.clock(c.review.get(1).read().start));
    assertEquals(1, ModelTransport.requests.size());
  }

  @Test
  public void removalOfLastDraftIsReversibleAndNeverCancelsCalendar() throws Exception {
    SecretaryController c = load();
    answer(task("first", "复习英语", 14));
    tell(c, "帮我安排英语");
    tell(c, "英语先不学了");
    assertTrue(c.memory.pending.isEmpty());
    assertNull(c.batch);
    tell(c, "撤销");
    assertEquals("复习英语", c.review.get(0).read().title);
    assertTrue(c.state.events.isEmpty());
    assertEquals(1, ModelTransport.requests.size());
  }

  @Test
  public void severalSavedEntriesRequireSelectionAndOfferFreeTimesForAPeriod() throws Exception {
    SecretaryController c = load();
    answer(task("first", "整理笔记", 14), task("second", "写论文", 16));
    tell(c, "安排两件事");
    tell(c, "就这样安排");
    assertEquals(2, c.state.events.size());
    tell(c, "刚才那个改到后天上午");
    assertEquals(2, c.changes.choices.size());
    tell(c, "第二个");
    assertEquals(3, c.changes.choices.size());
    assertNull(c.batch);
    tell(c, "第一个");
    assertEquals("写论文", c.batch.originalEdit().title);
    assertEquals(Time.today().plusDays(2) + " 08:00", Time.format(c.review.get(0).read().start));
    tell(c, "保留原日程");
    assertNull(c.batch);
    assertEquals(2, c.state.events.size());
    assertEquals(1, ModelTransport.requests.size());
  }

  @Test
  public void manualCardEditsStayLocalDuringCorrectionAndNewModelTurn() throws Exception {
    SecretaryController c = load();
    String first = task("reading", "读论文", 14);
    answer(first);
    tell(c, "明天读论文");
    c.review.get(0).values.put(ScheduleForm.TITLE, "PRIVATE_CARD_TITLE");
    c.review.get(0).values.put(ScheduleForm.LOCATION, "PRIVATE_CARD_PLACE");
    c.review.get(0).values.put(ScheduleForm.LEAD, "47");
    tell(c, "多看半小时");
    answer(first, task("english", "英语", 16));
    tell(c, "再加一项英语");
    String outgoing = ModelTransport.requests.get(1).toString();
    assertFalse(outgoing.contains("PRIVATE_CARD"));
    assertFalse(outgoing.contains("localFields"));
    assertEquals("PRIVATE_CARD_TITLE", c.review.get(0).read().title);
    assertEquals("PRIVATE_CARD_PLACE", c.review.get(0).read().location);
    assertEquals(47, c.review.get(0).read().origin.lead);
    assertEquals(90, c.review.get(0).read().end - c.review.get(0).read().start);
    tell(c, "删除英语");
    assertEquals(1, c.review.size());
    tell(c, "撤销上一步");
    assertEquals(2, c.review.size());
    assertEquals(2, ModelTransport.requests.size());
  }

  @Test
  public void askingTheModelAboutAnEditedCardHidesAllManualFields() throws Exception {
    SecretaryController c = load();
    String first = task("item", "看论文", 14);
    answer(first);
    tell(c, "看论文");
    c.review.get(0).values.put(ScheduleForm.TITLE, "PRIVATE_MANUAL_TITLE");
    c.review.get(0).values.put(ScheduleForm.LOCATION, "PRIVATE_MANUAL_PLACE");
    c.review.get(0).values.put(ScheduleForm.START, Time.today().plusDays(1) + " 14:17");
    answer(first);
    tell(c, "你觉得这样安排合理吗？");
    String outgoing = ModelTransport.requests.get(1).toString();
    assertFalse(outgoing.contains("PRIVATE_MANUAL"));
    assertFalse(outgoing.contains(Time.today().plusDays(1) + " 14:17"));
    Model.Event edited = c.review.get(0).read();
    assertEquals("PRIVATE_MANUAL_TITLE", edited.title);
    assertEquals("PRIVATE_MANUAL_PLACE", edited.location);
    assertEquals("14:17", Time.clock(edited.start));
    assertEquals(43, edited.end - edited.start);
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "w393dp-h851dp-mdpi")
  public void savedTimeIsComparedBeforeApprovalAndCanBeKept() throws Exception {
    answer(task("first", "写论文", 14), task("other", "复习英语", 16));
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      android.view.View root = a.findViewById(android.R.id.content);
      until("载入", () -> a.findViewById(R.id.sendMessage).isEnabled());
      android.widget.EditText input = a.findViewById(R.id.composer);
      android.view.View send = a.findViewById(R.id.sendMessage);
      button(root, "记住，我喜欢晚上读论文").performClick();
      assertEquals("记住，我喜欢晚上读论文", input.getText().toString());
      assertTrue(ModelTransport.requests.isEmpty());
      input.clearFocus();
      for (String s : new String[] {"明天下午，写论文和英语各安排一小时。", "英语先不学了", "那就多写半个小时"}) {
        input.setText(s);
        send.performClick();
        until(s, send::isEnabled);
      }
      assertTrue(contains(root, "14:00 – 15:30"));
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(450));
      capture(a, "change-draft");
      button(root, "就这样安排").performClick();
      until("保存", () -> send.isEnabled() && contains(root, "安排好了"));
      input.setText("刚才那个推迟半小时");
      send.performClick();
      until("对照", () -> button(root, "确认改期") != null);
      assertTrue(contains(root, "原时间"));
      assertTrue(contains(root, "14:30 – 16:00"));
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(450));
      capture(a, "change-saved");
      button(root, "保留原日程").performClick();
      assertNull(button(root, "确认改期"));
      assertEquals(
          "14:00",
          Time.clock(background(() -> Repository.get(context).load()).events.get(0).start));
      assertEquals(1, ModelTransport.requests.size());
    }
  }

  @Test
  public void preferenceDialogResetsAllFieldsUsingTheSchedulingDefaults() throws Exception {
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      android.view.View root = a.findViewById(android.R.id.content);
      until("快捷入口", () -> button(root, "我的偏好") != null);
      button(root, "我的偏好").performClick();
      android.app.AlertDialog editor =
          org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      java.util.List<android.widget.EditText> fields =
          all(editor.getWindow().getDecorView(), android.widget.EditText.class);
      fields.get(0).setText("09:30");
      fields.get(1).setText("20:45");
      fields.get(2).setText("20");
      fields.get(3).setText("晚上读论文");
      editor.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
      SecretaryProfile defaults = new SecretaryProfile();
      assertEquals(SecretaryProfile.clock(defaults.first), fields.get(0).getText().toString());
      assertEquals(SecretaryProfile.clock(defaults.last), fields.get(1).getText().toString());
      assertEquals(Integer.toString(defaults.lead), fields.get(2).getText().toString());
      assertEquals("", fields.get(3).getText().toString());
      editor.dismiss();
    }
  }
}
