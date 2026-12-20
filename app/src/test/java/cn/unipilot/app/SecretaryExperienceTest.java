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

  private android.net.Uri textFile() {
    android.net.Uri uri = android.net.Uri.parse("content://files/secret.txt");
    org.robolectric.Shadows.shadowOf(context.getContentResolver())
        .registerInputStream(
            uri,
            new java.io.ByteArrayInputStream(
                "SELECTED_ONLY 复习导数\n\nPRIVATE_OTHER 联系电话 13800138000"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    return uri;
  }

  @Test
  public void onlyReviewedPassagesLeaveTheDeviceOnce() throws Exception {
    SecretaryController c = load();
    c.importFile(textFile(), true);
    until("本机文件", () -> !c.busy);
    assertTrue(ModelTransport.requests.isEmpty());
    assertFalse(c.memory.staged.content.contains("13800138000"));
    UniPilotApp.IO.submit(() -> {}).get();
    SecretaryController restored = load();
    assertFalse(
        SecretaryCloud.body("m", restored.memory, Time.now()).toString().contains("PRIVATE_OTHER"));
    var parts = ExcerptDialog.passages(restored.memory.staged.content);
    assertEquals(2, parts.size());
    ModelTransport.replies.add("{\"reply\":\"收到\",\"intent\":\"chat\"}");
    restored.submitExcerpt(parts.get(0));
    until("选段分析", () -> !restored.busy);
    String payload = ModelTransport.requests.get(0).toString();
    assertTrue(payload.contains("SELECTED_ONLY"));
    assertFalse(payload.contains("PRIVATE_OTHER"));
    assertNull(restored.memory.staged);
    assertNull(restored.memory.document);
    ModelTransport.replies.add("{\"reply\":\"好\",\"intent\":\"chat\"}");
    tell(restored, "你好啊");
    assertFalse(ModelTransport.requests.get(1).toString().contains("SELECTED_ONLY"));
  }

  @Test
  public void failureDoesNotAttachExcerptToNewTurn() throws Exception {
    SecretaryController c = load();
    c.importFile(textFile(), true);
    until("本机文件", () -> !c.busy);
    c.submitExcerpt("SELECTED_ONLY");
    until("离线", () -> !c.busy);
    assertTrue(c.retryable);
    assertTrue(c.memory.document.once);
    ModelTransport.replies.add("{\"reply\":\"你好\",\"intent\":\"chat\"}");
    tell(c, "聊聊天吧");
    assertFalse(ModelTransport.requests.get(1).toString().contains("SELECTED_ONLY"));
    assertNull(c.memory.document);
  }

  @Test
  public void readingCanBeCancelledBeforeSending() throws Exception {
    SecretaryController c = load();
    c.importFile(textFile(), false);
    c.cancelReading();
    assertFalse(c.busy);
    UniPilotApp.IO.submit(() -> {}).get();
    assertNull(load().memory.document);
    assertFalse(c.memory.readingFile);
    assertTrue(ModelTransport.requests.isEmpty());
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "w393dp-h851dp-mdpi")
  public void offlineShowcaseSchedulesBothPathsAndDiscardsItsCalendar() throws Exception {
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity activity = screen.get();
      until("启动", () -> activity.findViewById(R.id.sendMessage).isEnabled());
      activity.findViewById(R.id.preferencesTab).performClick();
      button(activity.findViewById(R.id.root), "比赛演示 · 离线体验").performClick();
      android.app.Dialog dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
      android.view.View root = dialog.getWindow().getDecorView();
      for (boolean extended : new boolean[] {true, false}) {
        assertTrue(contains(root, "全程离线"));
        button(root, extended ? "1 小时" : "30 分钟").performClick();
        assertTrue(contains(root, "19:00"));
        assertTrue(contains(root, "复习英语"));
        button(root, "英语先不学了").performClick();
        assertFalse(contains(root, "复习英语"));
        button(root, extended ? "多读半个小时" : "时长不变").performClick();
        assertTrue(contains(root, extended ? "90 分钟" : "30 分钟"));
        button(root, "确认安排").performClick();
        assertTrue(contains(root, "19:00"));
        assertTrue(contains(root, "20:00"));
        if (extended) captureView(root, "showcase-move");
        button(root, "确认调整").performClick();
        assertTrue(contains(root, "1 项已到结束时间"));
        button(root, extended ? "读论文完成了60%" : "读论文还剩25%").performClick();
        assertTrue(contains(root, extended ? "36 分钟" : "8 分钟"));
        assertTrue(contains(root, "19:00"));
        assertFalse(contains(root, "13800000000"));
        if (extended) captureView(root, "showcase-summary");
        button(root, extended ? "重新体验" : "结束演示").performClick();
      }
      assertFalse(dialog.isShowing());
      assertTrue(ModelTransport.requests.isEmpty());
      Model.State actual = background(() -> Repository.get(context).load());
      assertTrue(actual.events.isEmpty());
      assertTrue(actual.alarms.isEmpty());
      assertTrue(load().profile.topics.isEmpty());
    }
  }

  @Test
  public void fullProgressRequestsCompletionInsteadOfRescheduling() throws Exception {
    long now = Time.now();
    Model.Event past = new Model.Event("read", "读论文", "", now - 65, now - 5, 0, 0);
    past.origin = new Model.Origin();
    past.origin.source = "秘书对话";
    past.origin.group = "reading";
    background(
        () -> {
          Repository repo = Repository.get(context);
          Model.State state = repo.load();
          state.events.add(past);
          repo.save(state, state.revision, false);
          return null;
        });
    SecretaryController c = load();
    tell(c, "读论文完成了100%");
    assertNull(c.memory.followUp);
    assertFalse(c.state.event("read").done);
    assertTrue(c.changes.choices.containsKey("标记完成"));
    c.changes.choose("标记完成");
    until("标记完成", () -> !c.busy);
    assertTrue(c.state.event("read").done);
    assertTrue(ModelTransport.requests.isEmpty());
  }
}
