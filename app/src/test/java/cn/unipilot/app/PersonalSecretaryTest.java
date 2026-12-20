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
}
