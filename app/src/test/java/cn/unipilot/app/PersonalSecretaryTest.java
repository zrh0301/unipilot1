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
}
