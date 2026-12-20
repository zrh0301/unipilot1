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
}
