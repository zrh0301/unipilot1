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
public class SecretaryExperienceTest {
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
  public void missingAnswersAreResolvedInOrderWithoutExtraUploads() throws Exception {
    SecretaryController c = load();
    ModelTransport.replies.add(
        "{\"reply\":\"什么时候交？\",\"intent\":\"chat\",\"tasks\":[{\"id\":\"x\",\"longTerm\":true,\"title\":\"实验报告\"}]}");
    tell(c, "帮我安排实验报告");
    assertTrue(c.question().options.contains("明天 22:00"));
    tell(c, "明天 22:00");
    assertTrue(c.question().options.contains("2 小时"));
    tell(c, "2 小时");
    assertNotNull(c.batch);
    assertEquals(120, c.memory.pending.get(0).minutes);
    assertTrue(c.state.events.isEmpty());
    assertEquals(1, ModelTransport.requests.size());
    tell(c, "明天什么时候有空？");
    assertNotNull(c.batch);
    assertEquals(1, ModelTransport.requests.size());
  }

  @Test
  public void localQuestionsAndStyleArePrivate() throws Exception {
    SecretaryController c = load();
    tell(c, "说话简洁一点");
    tell(c, "我接下来做什么");
    assertEquals(1, load().profile.tone);
    assertTrue(ModelTransport.requests.isEmpty());
    ModelTransport.replies.add("{\"reply\":\"你好\",\"intent\":\"chat\"}");
    tell(c, "你好");
    String data = ModelTransport.requests.get(0).toString();
    assertTrue(data.contains("先给结论"));
    assertFalse(data.contains("说话简洁一点"));
    assertFalse(data.contains("我接下来做什么"));
  }

  @Test
  public void tirednessAndReviewStayLocalAndRequireExplicitApproval() throws Exception {
    SecretaryController c = load();
    tell(c, "我今天有点累了");
    assertEquals(3, c.changes.choices.size());
    tell(c, "先不改");
    tell(c, "今日复盘");
    assertTrue(c.memory.messages.get(c.memory.messages.size() - 1).text.contains("已标记完成"));
    assertTrue(ModelTransport.requests.isEmpty());
    assertTrue(c.state.events.isEmpty());
  }

  @Test
  public void readerRejectsNetworkVoicesAndMasksSpeech() {
    android.speech.tts.Voice online =
        new android.speech.tts.Voice(
            "network", java.util.Locale.CHINA, 300, 300, true, java.util.Collections.emptySet());
    android.speech.tts.Voice local =
        new android.speech.tts.Voice(
            "local", java.util.Locale.CHINA, 300, 300, false, java.util.Collections.emptySet());
    assertNull(VoiceReader.offline(java.util.Set.of(online)));
    assertEquals(local, VoiceReader.offline(java.util.Set.of(online, local)));
    String safe = VoiceReader.clean("联系小林，电话 13800138000", "小林");
    assertFalse(safe.contains("13800138000"));
    assertFalse(safe.contains("小林"));
  }

  @Test
  public void spokenReplyIsPreviewedAndNeverAutoSends() throws Exception {
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      until("启动", () -> a.findViewById(R.id.sendMessage).isEnabled());
      android.widget.EditText composer = a.findViewById(R.id.composer);
      composer.setText("今日简报");
      a.findViewById(R.id.sendMessage).performClick();
      android.widget.TextView reply =
          all(a.findViewById(R.id.chatMessages), android.widget.TextView.class).stream()
              .filter(v -> v.getText().toString().contains("已确认的日程"))
              .findFirst()
              .get();
      reply.performLongClick();
      until("朗读核对", () -> org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() != null);
      android.app.AlertDialog dialog =
          org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      assertEquals("开始朗读", dialog.getButton(-1).getText().toString());
      screen.pause();
      assertFalse(dialog.isShowing());
      assertTrue(ModelTransport.requests.isEmpty());
    }
  }
}
