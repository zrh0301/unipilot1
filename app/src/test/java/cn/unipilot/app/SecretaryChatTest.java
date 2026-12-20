package cn.unipilot.app;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.*;
import android.content.*;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    shadows = {AndroidFlowTest.EphemeralKey.class, SecretaryChatTest.ModelTransport.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class SecretaryChatTest {
  @Implements(value = Network.class, isInAndroidSdk = false)
  public static class ModelTransport {
    static final Queue<String> replies = new ConcurrentLinkedQueue<>();
    static final List<JsonObject> requests = new CopyOnWriteArrayList<>();
    static int weatherAttempts;

    @Implementation
    protected static JsonObject request(
        String endpoint, String method, String token, JsonObject body) throws Exception {
      if (!endpoint.equals("https://model.example/v1/chat/completions"))
        throw new AssertionError("Unexpected network destination");
      requests.add(body.deepCopy());
      String reply = replies.poll();
      if (reply == null) throw new IOException("offline");
      if (reply.equals("HTTP_429")) throw new Network.HttpFailure(429);
      if (reply.equals("TIMEOUT")) throw new java.net.SocketTimeoutException("synthetic timeout");
      JsonObject msg = new JsonObject(), choice = new JsonObject(), result = new JsonObject();
      JsonArray choices = new JsonArray();
      msg.addProperty("content", reply);
      choice.add("message", msg);
      choices.add(choice);
      result.add("choices", choices);
      return result;
    }

    @Implementation
    protected static JsonObject weather(String endpoint, boolean brief) throws Exception {
      weatherAttempts++;
      throw new java.net.SocketTimeoutException("synthetic weather timeout");
    }
  }

  private Repository repo;
  final LocalDate day = Time.today().plusDays(1);

  long at(int h, int m) {
    return Time.at(day, h, m);
  }

  static <T> T background(Callable<T> work) throws Exception {
    return UniPilotApp.WORK.submit(work).get(15, TimeUnit.SECONDS);
  }

  @Before
  public void setup() throws Exception {
    ModelTransport.replies.clear();
    ModelTransport.requests.clear();
    ModelTransport.weatherAttempts = 0;
    Context c = RuntimeEnvironment.getApplication();
    c.getSharedPreferences("private_settings", Context.MODE_PRIVATE).edit().clear().commit();
    new Settings(c)
        .model(new Settings.ModelConfig("https://model.example/v1", "test-model", "synthetic-key"));
    repo = Repository.get(c);
    background(
        () -> {
          State s = repo.load();
          Reminders.cancelAll(c, s);
          repo.save(new State(), s.revision, false);
          return null;
        });
    shadowOf(c.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
    org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true);
  }

  static <T extends View> List<T> all(View root, Class<T> type) {
    List<T> out = new ArrayList<>();
    if (type.isInstance(root)) out.add(type.cast(root));
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) out.addAll(all(group.getChildAt(i), type));
    }
    return out;
  }

  static Button button(View root, String label) {
    for (Button b : all(root, Button.class)) if (label.contentEquals(b.getText())) return b;
    return null;
  }

  static boolean contains(View root, String text) {
    for (TextView t : all(root, TextView.class))
      if (t.getText().toString().contains(text)) return true;
    return false;
  }

  static void until(String why, BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    do {
      shadowOf(Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(20);
    } while (System.nanoTime() < end);
    fail(why);
  }

  private void ready(MainActivity a) throws Exception {
    until("会话未载入", () -> a.findViewById(R.id.sendMessage).isEnabled());
  }

  private void send(MainActivity a, String message) {
    ((EditText) a.findViewById(R.id.composer)).setText(message);
    a.findViewById(R.id.sendMessage).performClick();
  }

  private String item(String id, String title, int minutes, String from, String until) {
    return "{\"id\":\""
        + id
        + "\",\"title\":\""
        + title
        + "\",\"minutes\":"
        + minutes
        + ",\"date\":\""
        + day
        + "\",\"from\":\""
        + from
        + "\",\"until\":\""
        + until
        + "\"}";
  }

  @Test
  public void mainIsAConversationAndTwoTurnsProduceOneConfirmedBatch() throws Exception {
    background(
        () -> {
          State s = repo.load();
          s.fixed.add(new Fixed("PRIVATE_CALENDAR", new Model.Window(at(14, 0), at(15, 0))));
          repo.save(s, s.revision, false);
          return null;
        });
    String tasks =
        item("report", "实验报告", 0, day + " 14:00", day + " 18:00")
            + ","
            + item("math", "复习高数", 60, day + " 14:00", day + " 18:00");
    ModelTransport.replies.add(
        "{\"reply\":\"实验报告大约需要多久？\",\"intent\":\"chat\",\"tasks\":[" + tasks + "]}");
    ModelTransport.replies.add(
        "{\"reply\":\"好，我把两件事都放到明天下午，避开已有的课。\",\"intent\":\"schedule\",\"tasks\":["
            + tasks.replace("\"minutes\":0", "\"minutes\":90")
            + "]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      assertEquals(View.VISIBLE, a.findViewById(R.id.chatPage).getVisibility());
      assertNull(a.findViewById(R.id.todayTab));
      assertNotNull(a.findViewById(R.id.preferencesTab));
      assertEquals(1, all(a.findViewById(R.id.chatPage), EditText.class).size());
      assertNull(button(root, "AI 帮我理解"));
      send(a, "明天下午要复习高数，还要写实验报告。");
      until(
          "没有自然追问",
          () -> contains(root, "实验报告大约需要多久？") && a.findViewById(R.id.sendMessage).isEnabled());
      assertTrue(background(repo::load).events.isEmpty());
      send(a, "报告九十分钟，高数一小时");
      until("没有出现整份日程建议", () -> button(root, "就这样安排") != null);
      assertTrue(contains(root, "15:10"));
      assertTrue(contains(root, "17:50"));
      assertTrue(background(repo::load).alarms.isEmpty());
      String outgoing = ModelTransport.requests.get(1).toString();
      assertTrue(outgoing.contains("明天下午要复习高数"));
      assertTrue(outgoing.contains("大约需要多久"));
      assertFalse(outgoing.contains("PRIVATE_CALENDAR"));
      send(a, "就这样安排");
      until("没有保存", () -> contains(root, "安排好了") && a.findViewById(R.id.sendMessage).isEnabled());
      State saved = background(repo::load);
      assertEquals(2, saved.events.size());
      assertEquals(2, saved.alarms.size());
      assertEquals(2, ModelTransport.requests.size());
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.nextDay).performClick();
      assertTrue(contains(a.findViewById(R.id.calendarTimeline), "实验报告"));
      assertTrue(contains(a.findViewById(R.id.calendarTimeline), "复习高数"));
    }
  }

  @Test
  public void clickingFreeCalendarTimeCarriesItIntoChatAndSurvivesRestart() throws Exception {
    ModelTransport.replies.add(
        "{\"reply\":\"好，这段空档给你留九十分钟复习。\",\"intent\":\"schedule\",\"tasks\":["
            + item("study", "复习", 90, "", "")
            + "]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.nextDay).performClick();
      View free = null;
      for (View v : all(a.findViewById(R.id.calendarTimeline), View.class))
        if (v.getContentDescription() != null
            && v.getContentDescription().toString().startsWith("空闲 " + day + " 10:00")) {
          free = v;
          break;
        }
      assertNotNull(free);
      free.performClick();
      assertEquals(View.VISIBLE, a.findViewById(R.id.chatPage).getVisibility());
      assertTrue(
          ((TextView) a.findViewById(R.id.selectedTime)).getText().toString().contains("10:00"));
      send(a, "我想复习九十分钟");
      View root = a.findViewById(android.R.id.content);
      until("没有按选中空档规划", () -> button(root, "就这样安排") != null);
      button(root, "就这样安排").performClick();
      until("没有确认保存", () -> contains(root, "安排好了") && a.findViewById(R.id.sendMessage).isEnabled());
      Event e = background(repo::load).events.get(0);
      assertEquals(at(10, 0), e.start);
      assertEquals(at(11, 30), e.end);
    }
    UniPilotApp.IO.submit(() -> true).get(10, TimeUnit.SECONDS);
    try (ActivityController<MainActivity> second =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = second.get();
      ready(a);
      assertTrue(contains(a.findViewById(R.id.chatMessages), "我想复习九十分钟"));
      assertNull(button(a.findViewById(android.R.id.content), "就这样安排"));
      assertEquals(1, background(repo::load).events.size());
    }
  }

  @Test
  public void offlineMessageCanRetryWithoutRetypingOrWritingCalendar() throws Exception {
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "今天有点累，先陪我聊聊");
      until("没有重试入口", () -> button(root, "重试") != null);
      ModelTransport.replies.add("{\"reply\":\"当然。今天最累的是什么？\",\"intent\":\"chat\",\"tasks\":[]}");
      button(root, "重试").performClick();
      until(
          "不能延续原问题",
          () -> contains(root, "今天最累的是什么") && a.findViewById(R.id.sendMessage).isEnabled());
      assertEquals(2, ModelTransport.requests.size());
      assertTrue(ModelTransport.requests.get(1).toString().contains("先陪我聊聊"));
      assertTrue(background(repo::load).events.isEmpty());
    }
  }

  @Test
  public void requestExportContainsNoPrivateCalendarOrCredentials() throws Exception {
    Secretary.Memory memory = new Secretary.Memory();
    memory.messages.add(new Secretary.Message("assistant", "PRIVATE_SCHEDULE", true));
    memory.messages.add(new Secretary.Message("user", "明天下午想复习高数一小时、写实验报告九十分钟，请帮我安排。", false));
    JsonObject request = SecretaryCloud.body("qwen3.8-flash", memory, Time.now());
    assertFalse(request.toString().contains("PRIVATE_SCHEDULE"));
    assertFalse(request.has("tools"));
    assertFalse(request.toString().contains("synthetic-key"));
    Path target = Paths.get("build/reports/secretary-live-request.json");
    Files.createDirectories(target.getParent());
    Files.write(target, request.toString().getBytes(StandardCharsets.UTF_8));
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "w393dp-h851dp-mdpi")
  public void renderChatAndCalendarForVisualReview() throws Exception {
    ModelTransport.replies.add(
        "{\"reply\":\"好，明天下午先复习，再写实验报告。我帮你避开已经有的课。\",\"intent\":\"schedule\",\"tasks\":["
            + item("math", "复习高数", 60, day + " 14:00", day + " 18:00")
            + ","
            + item("report", "实验报告", 90, day + " 14:00", day + " 18:00")
            + "]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      capture(a, "chat-empty");
      a.findViewById(R.id.addAttachment).performClick();
      capture(a, "plus");
      a.findViewById(R.id.preferencesTab).performClick();
      capture(a, "preferences");
      a.findViewById(R.id.tasksTab).performClick();
      button(a.findViewById(android.R.id.content), "主动规划任务").performClick();
      ModelTransport.replies.clear();
      ModelTransport.replies.add(
          new WorkspaceFlowTest()
              .projectReply(
                  "完成操作系统实验",
                  240,
                  day.plusDays(2) + " 20:00",
                  "分析调度算法",
                  "编写核心代码",
                  "测试与调试",
                  "整理实验报告"));
      send(a, "帮我完成文件中的操作系统实验");
      until("长期任务卡片未生成", () -> button(a.findViewById(android.R.id.content), "就这样安排") != null);
      capture(a, "project-card");
      button(a.findViewById(android.R.id.content), "查看 4 个子任务").performClick();
      capture(a, "project-preview");
      button(a.findViewById(android.R.id.content), "就这样安排").performClick();
      until("分日计划未保存", () -> contains(a.findViewById(android.R.id.content), "安排好了"));
      a.findViewById(R.id.tasksTab).performClick();
      capture(a, "tasks");
      ModelTransport.replies.add(
          "{\"reply\":\"好，明天下午先复习，再写实验报告。\",\"intent\":\"schedule\",\"tasks\":["
              + item("math", "复习高数", 60, day + " 14:00", day + " 18:00")
              + ","
              + item("report", "实验报告", 90, day + " 14:00", day + " 18:00")
              + "]}");
      a.findViewById(R.id.chatTab).performClick();
      send(a, "明天下午复习高数一小时，再写九十分钟实验报告");
      until("未收到建议", () -> button(a.findViewById(android.R.id.content), "就这样安排") != null);
      capture(a, "chat-plan");
      button(a.findViewById(android.R.id.content), "就这样安排").performClick();
      until("建议未保存", () -> contains(a.findViewById(android.R.id.content), "安排好了"));
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.nextDay).performClick();
      capture(a, "calendar");
      openEvent(a, "复习高数");
      AlertDialog editor = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      captureView(editor.getWindow().getDecorView(), "schedule-editor");
    }
  }

  static void capture(MainActivity a, String name) throws Exception {
    captureView(a.findViewById(R.id.root), name);
  }

  private static void captureView(View root, String name) throws Exception {
    int width = 393, height = 851;
    root.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
    root.layout(0, 0, width, height);
    shadowOf(Looper.getMainLooper()).idle();
    android.graphics.Bitmap bitmap =
        android.graphics.Bitmap.createBitmap(
            width, height, android.graphics.Bitmap.Config.ARGB_8888);
    android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
    canvas.drawColor(android.graphics.Color.rgb(245, 246, 242));
    root.draw(canvas);
    Path output = Paths.get("build/reports/ui/" + name + ".png");
    Files.createDirectories(output.getParent());
    try (java.io.OutputStream out = Files.newOutputStream(output)) {
      assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out));
    }
  }

  @Test
  public void savedBatchDoesNotPolluteSecondAndThirdRequests() throws Exception {
    ModelTransport.replies.add(
        "{\"reply\":\"先把高数放在明天下午。\",\"intent\":\"schedule\",\"tasks\":["
            + item("first", "复习高数", 60, day + " 14:00", day + " 16:00")
            + "]}");
    ModelTransport.replies.add(
        "{\"reply\":\"晚上给你留半小时读论文。\",\"intent\":\"schedule\",\"tasks\":["
            + item("second", "读论文", 30, day + " 19:00", day + " 20:00")
            + "]}");
    ModelTransport.replies.add(
        "{\"reply\":\"再给你找一段写报告的时间。\",\"intent\":\"schedule\",\"tasks\":["
            + item("third", "写报告", 45, day + " 16:00", day + " 18:00")
            + "]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "明天下午复习高数一小时");
      until("第一批建议没有生成", () -> button(root, "就这样安排") != null);
      send(a, "就这样安排");
      until(
          "第一批未保存",
          () ->
              a.findViewById(R.id.sendMessage).isEnabled()
                  && button(root, "就这样安排") == null
                  && contains(root, "安排好了"));
      assertEquals(1, background(repo::load).events.size());
      send(a, "再帮我安排明晚读论文半小时");
      until("第二批建议没有生成", () -> button(root, "就这样安排") != null);
      JsonArray second = ModelTransport.requests.get(1).getAsJsonArray("messages");
      assertFalse("上一批高数和确认语句不应再变成待处理消息", second.toString().contains("明天下午复习高数一小时"));
      assertFalse(second.toString().contains("\"content\":\"就这样安排\""));
      assertEquals("user", second.get(1).getAsJsonObject().get("role").getAsString());
      button(root, "就这样安排").performClick();
      until(
          "第二批未保存",
          () -> a.findViewById(R.id.sendMessage).isEnabled() && button(root, "就这样安排") == null);
      assertEquals(2, background(repo::load).events.size());
      send(a, "明天下午再写四十五分钟报告");
      until("第三批建议没有生成", () -> button(root, "就这样安排") != null);
      assertFalse(
          ModelTransport.requests
              .get(2)
              .getAsJsonArray("messages")
              .toString()
              .contains("再帮我安排明晚读论文半小时"));
      send(a, "确认");
      until(
          "第三批未保存",
          () -> a.findViewById(R.id.sendMessage).isEnabled() && button(root, "就这样安排") == null);
      assertEquals(3, background(repo::load).events.size());
      assertEquals(3, background(repo::load).alarms.size());
      assertEquals(3, ModelTransport.requests.size());
      Path folder = Paths.get("../.local");
      Files.createDirectories(folder);
      for (int i = 0; i < ModelTransport.requests.size(); i++) {
        JsonObject request = ModelTransport.requests.get(i).deepCopy();
        request.addProperty("model", "qwen3.8-flash");
        request.addProperty("enable_thinking", false);
        JsonObject format = new JsonObject();
        format.addProperty("type", "json_object");
        request.add("response_format", format);
        Files.write(
            folder.resolve("fixed-request-" + (i + 1) + ".json"),
            request.toString().getBytes(StandardCharsets.UTF_8));
      }
    }
  }

  @Test
  public void oldSavedConversationIsMigratedWithoutClearingHistory() throws Exception {
    Secretary.Memory old = new Secretary.Memory();
    old.messages.add(new Secretary.Message("user", "以前的高数任务", false));
    old.messages.add(new Secretary.Message("assistant", "先复习。", false));
    old.messages.add(new Secretary.Message("user", "就这样安排", false));
    old.messages.add(new Secretary.Message("assistant", "安排好了，已经加入你的日程。到时间我会提醒你，日程页也能随时查看。", true));
    old.messages.add(new Secretary.Message("user", "下一件事是读论文", false));
    JsonArray messages = SecretaryCloud.body("test", old, Time.now()).getAsJsonArray("messages");
    assertEquals(2, messages.size());
    assertEquals("下一件事是读论文", messages.get(1).getAsJsonObject().get("content").getAsString());
    assertEquals(5, old.messages.size());
  }

  @Test
  public void filteredLocalMessagesCannotLeaveAdjacentSameRoleApiTurns() {
    Secretary.Memory m = new Secretary.Memory();
    m.messages.add(new Secretary.Message("user", "任务一", false));
    m.messages.add(new Secretary.Message("assistant", "PRIVATE_LOCAL_REPLY", true));
    m.messages.add(new Secretary.Message("user", "补充一分钟", false));
    JsonArray messages = SecretaryCloud.body("test", m, Time.now()).getAsJsonArray("messages");
    assertEquals(2, messages.size());
    String combined = messages.get(1).getAsJsonObject().get("content").getAsString();
    assertTrue(combined.contains("任务一"));
    assertTrue(combined.contains("补充一分钟"));
    assertFalse(combined.contains("PRIVATE_LOCAL_REPLY"));
  }

  @Test
  public void invalidReplyAfterSavedBatchIsNotReportedAsConnectionFailure() throws Exception {
    ModelTransport.replies.add(
        "{\"reply\":\"先安排复习。\",\"intent\":\"schedule\",\"tasks\":["
            + item("first", "复习", 30, day + " 14:00", day + " 16:00")
            + "]}");
    ModelTransport.replies.add(
        "{\"reply\":\"又一项\",\"intent\":\"schedule\",\"tasks\":[{\"title\":\"读论文\",\"date\":\"明天\",\"minutes\":30}]}");
    ModelTransport.replies.add(
        "{\"reply\":\"半小时留给论文。\",\"intent\":\"schedule\",\"tasks\":["
            + item("second", "读论文", 30, day + " 18:00", day + " 20:00")
            + "]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "明天下午复习半小时");
      until("第一批没有生成", () -> button(root, "就这样安排") != null);
      button(root, "就这样安排").performClick();
      until(
          "第一批没有保存",
          () -> a.findViewById(R.id.sendMessage).isEnabled() && button(root, "就这样安排") == null);
      send(a, "再读半小时论文");
      until(
          "没有提示模型已返回但格式无效",
          () -> contains(root, "模型已经返回，但日程字段格式不完整") && button(root, "重试") != null);
      assertFalse(contains(root, "连不上模型"));
      assertEquals(1, background(repo::load).events.size());
      button(root, "重试").performClick();
      until("不能从第二条格式错误恢复", () -> button(root, "就这样安排") != null);
      button(root, "就这样安排").performClick();
      until(
          "第二条没有保存",
          () -> a.findViewById(R.id.sendMessage).isEnabled() && button(root, "就这样安排") == null);
      assertEquals(2, background(repo::load).events.size());
      assertEquals(3, ModelTransport.requests.size());
    }
  }

  @Test
  public void rateLimitAndModelTimeoutHaveSpecificMessagesAndCanRecover() throws Exception {
    ModelTransport.replies.add("HTTP_429");
    ModelTransport.replies.add("TIMEOUT");
    ModelTransport.replies.add("{\"reply\":\"现在可以继续了。\",\"intent\":\"chat\",\"tasks\":[]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "陪我聊聊");
      until("限流被误报", () -> contains(root, "HTTP 429") && button(root, "重试") != null);
      button(root, "重试").performClick();
      until("模型超时未明确显示", () -> contains(root, "等待模型服务回复超时") && button(root, "重试") != null);
      button(root, "重试").performClick();
      until(
          "恢复后仍无法聊天",
          () -> contains(root, "现在可以继续了") && a.findViewById(R.id.sendMessage).isEnabled());
      assertTrue(background(repo::load).events.isEmpty());
      assertEquals(3, ModelTransport.requests.size());
    }
  }

  @Test
  public void weatherFailureKeepsUnderstoodTasksAndRetriesOnlyWeather() throws Exception {
    String tasks =
        item("run", "跑步", 30, day + " 18:00", day + " 20:00")
            .replace("}", ",\"outdoor\":true,\"city\":\"北京\"}");
    ModelTransport.replies.add(
        "{\"reply\":\"我先看北京明晚的天气。\",\"intent\":\"schedule\",\"tasks\":[" + tasks + "]}");
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "明晚在北京跑步半小时");
      until("天气超时被误报成模型断开", () -> contains(root, "等待天气服务回复超时") && button(root, "重试") != null);
      assertEquals(1, ModelTransport.requests.size());
      assertEquals(1, ModelTransport.weatherAttempts);
      button(root, "重试").performClick();
      until(
          "没有只重试天气",
          () ->
              ModelTransport.weatherAttempts == 2 && a.findViewById(R.id.sendMessage).isEnabled());
      assertEquals(1, ModelTransport.requests.size());
      assertTrue(background(repo::load).events.isEmpty());
      ModelTransport.replies.add(
          "{\"reply\":\"改为室内拉伸。\",\"intent\":\"schedule\",\"tasks\":["
              + item("stretch", "室内拉伸", 30, day + " 18:00", day + " 20:00")
              + "]}");
      send(a, "那就改成室内拉伸，其他条件不变");
      until("天气故障后不能继续修改", () -> button(root, "就这样安排") != null);
      assertTrue(
          ModelTransport.requests
              .get(1)
              .getAsJsonArray("messages")
              .get(0)
              .getAsJsonObject()
              .get("content")
              .getAsString()
              .contains("\"title\":\"跑步\""));
      button(root, "就这样安排").performClick();
      until(
          "室内任务没有保存",
          () -> a.findViewById(R.id.sendMessage).isEnabled() && button(root, "就这样安排") == null);
      assertEquals("室内拉伸", background(repo::load).events.get(0).title);
    }
  }

  private static EditText field(View root, String label) {
    for (EditText edit : all(root, EditText.class))
      if (label.contentEquals(edit.getContentDescription())) return edit;
    throw new AssertionError("Missing field: " + label);
  }

  private static void openEvent(MainActivity activity, String title) {
    for (TextView text : all(activity.findViewById(R.id.calendarTimeline), TextView.class))
      if (title.contentEquals(text.getText())) {
        ((View) text.getParent()).performClick();
        return;
      }
    throw new AssertionError("Missing event: " + title);
  }

  private void proposal() {
    ModelTransport.replies.add(
        "{\"reply\":\"好，先安排复习。\",\"intent\":\"schedule\",\"tasks\":["
            + item("study", "复习高数", 60, day + " 14:00", day + " 18:00")
            + "]}");
  }

  @Test
  public void editedProposalSurvivesRefreshAndTypedConfirmationUsesTheCard() throws Exception {
    proposal();
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "明天下午复习高数");
      until("未生成卡片", () -> button(root, "就这样安排") != null);
      field(root, ScheduleForm.TITLE).setText("复习格密码");
      field(root, ScheduleForm.START).setText(day + " 16:00");
      field(root, ScheduleForm.END).setText(day + " 17:30");
      field(root, ScheduleForm.DEADLINE).setText(day + " 20:00");
      field(root, ScheduleForm.LEAD).setText("20");
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.chatTab).performClick();
      assertEquals("复习格密码", field(root, ScheduleForm.TITLE).getText().toString());
      assertTrue(background(repo::load).events.isEmpty());
      assertTrue(background(repo::load).alarms.isEmpty());
      send(a, "确认");
      until("未保存编辑值", () -> contains(root, "安排好了") && a.findViewById(R.id.sendMessage).isEnabled());
      Event e = background(repo::load).events.get(0);
      assertEquals("复习格密码", e.title);
      assertEquals(at(16, 0), e.start);
      assertEquals(at(17, 30), e.end);
      assertEquals(at(20, 0), e.origin.deadline);
      assertEquals(at(15, 40), background(repo::load).alarms.get(0).at);
      assertEquals(1, ModelTransport.requests.size());
    }
  }

  @Test
  public void invalidAndConflictingProposalsKeepEditsForCorrection() throws Exception {
    background(
        () -> {
          State s = repo.load();
          s.fixed.add(new Fixed("课程", new Model.Window(at(16, 0), at(17, 0))));
          repo.save(s, s.revision, false);
          return null;
        });
    proposal();
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "复习高数");
      until("未生成卡片", () -> button(root, "就这样安排") != null);
      field(root, ScheduleForm.TITLE).setText("保留这个名称");
      field(root, ScheduleForm.END).setText(day + " 13:00");
      button(root, "就这样安排").performClick();
      assertTrue(contains(root, "活动时间范围不正确"));
      assertEquals("保留这个名称", field(root, ScheduleForm.TITLE).getText().toString());
      field(root, ScheduleForm.START).setText(day + " 16:00");
      field(root, ScheduleForm.END).setText(day + " 17:00");
      button(root, "就这样安排").performClick();
      until("没有显示冲突", () -> contains(root, "冲突") && a.findViewById(R.id.sendMessage).isEnabled());
      assertEquals(day + " 16:00", field(root, ScheduleForm.START).getText().toString());
      assertTrue(background(repo::load).events.isEmpty());
      assertTrue(background(repo::load).alarms.isEmpty());
      field(root, ScheduleForm.START).setText(day + " 18:00");
      field(root, ScheduleForm.END).setText(day + " 19:00");
      button(root, "就这样安排").performClick();
      until(
          "晚餐时段未拦截", () -> contains(root, "晚餐预留") && a.findViewById(R.id.sendMessage).isEnabled());
      assertTrue(background(repo::load).events.isEmpty());
      field(root, ScheduleForm.START).setText(day + " 17:05");
      field(root, ScheduleForm.END).setText(day + " 17:35");
      button(root, "就这样安排").performClick();
      until("课后通勤未预留", () -> contains(root, "通勤") && a.findViewById(R.id.sendMessage).isEnabled());
      assertTrue(background(repo::load).alarms.isEmpty());
      field(root, ScheduleForm.START).setText(day + " 19:00");
      field(root, ScheduleForm.END).setText(day + " 20:00");
      button(root, "就这样安排").performClick();
      until(
          "修正后无法保存",
          () -> button(root, "就这样安排") == null && a.findViewById(R.id.sendMessage).isEnabled());
      assertEquals("保留这个名称", background(repo::load).events.get(0).title);
    }
  }

  @Test
  public void existingCalendarCardCanBeEditedAndCancelledWithoutDuplicateReminder()
      throws Exception {
    proposal();
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "安排复习");
      until("未生成卡片", () -> button(root, "就这样安排") != null);
      button(root, "就这样安排").performClick();
      until("未保存", () -> contains(root, "安排好了") && a.findViewById(R.id.sendMessage).isEnabled());
      Event before = background(repo::load).events.get(0);
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.nextDay).performClick();
      openEvent(a, before.title);
      AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      field(dialog.getWindow().getDecorView(), ScheduleForm.TITLE).setText("不保存的修改");
      dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
      assertEquals(before.title, background(repo::load).event(before.id).title);
      openEvent(a, before.title);
      dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      View editor = dialog.getWindow().getDecorView();
      field(editor, ScheduleForm.TITLE).setText("改为读论文");
      field(editor, ScheduleForm.START).setText(day + " 18:00");
      field(editor, ScheduleForm.END).setText(day + " 19:30");
      field(editor, ScheduleForm.LOCATION).setText("自习室");
      field(editor, ScheduleForm.LEAD).setText("15");
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      AlertDialog mealDialog = dialog;
      until(
          "编辑未检查晚餐",
          () ->
              contains(editor, "晚餐预留")
                  && mealDialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
      assertEquals(before.start, background(repo::load).event(before.id).start);
      field(editor, ScheduleForm.START).setText(day + " 19:00");
      field(editor, ScheduleForm.END).setText(day + " 20:30");
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      AlertDialog savedDialog = dialog;
      until("编辑未保存", () -> !savedDialog.isShowing());
      State saved = background(repo::load);
      Event updated = saved.event(before.id);
      assertEquals("改为读论文", updated.title);
      assertEquals(2, updated.version);
      assertEquals("自习室", updated.location);
      assertEquals(at(19, 0), updated.start);
      assertEquals(at(20, 30), updated.end);
      assertFalse(Planner.reminderIsCurrent(saved, before.id, before.version));
      assertEquals(
          1,
          saved.alarms.stream()
              .filter(alarm -> Planner.reminderIsCurrent(saved, alarm.eventId, alarm.version))
              .count());
      assertEquals(at(18, 45), saved.alarms.get(saved.alarms.size() - 1).at);
      assertTrue(contains(a.findViewById(R.id.calendarTimeline), "改为读论文"));
      Context c = RuntimeEnvironment.getApplication();
      background(
          () -> {
            Reminders.deliver(c, before.id, before.version);
            return null;
          });
      assertEquals(
          0, shadowOf(c.getSystemService(NotificationManager.class)).getAllNotifications().size());
    }
  }

  @Test
  public void savedEditorRejectsConflictAndStaleVersionWithoutLosingInputs() throws Exception {
    Event event = new Event("edited", "原活动", "", at(14, 0), at(15, 0), 0, 0);
    background(
        () -> {
          State s = repo.load();
          s.events.add(event);
          s.fixed.add(new Fixed("课程", new Model.Window(at(16, 0), at(17, 0))));
          repo.save(s, s.revision, false);
          return null;
        });
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.nextDay).performClick();
      openEvent(a, "原活动");
      AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      View editor = dialog.getWindow().getDecorView();
      field(editor, ScheduleForm.TITLE).setText("编辑中的名称");
      field(editor, ScheduleForm.START).setText(day + " 16:00");
      field(editor, ScheduleForm.END).setText(day + " 17:00");
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until(
          "冲突未提示",
          () ->
              contains(editor, "冲突") && dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
      assertTrue(dialog.isShowing());
      assertEquals("编辑中的名称", field(editor, ScheduleForm.TITLE).getText().toString());
      assertEquals(at(14, 0), background(repo::load).event("edited").start);
      background(
          () -> {
            State s = repo.load();
            s.event("edited").version++;
            repo.save(s, s.revision, false);
            return null;
          });
      field(editor, ScheduleForm.START).setText(day + " 18:00");
      field(editor, ScheduleForm.END).setText(day + " 19:00");
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until(
          "旧版本未拦截",
          () ->
              contains(editor, "已经被修改")
                  && dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
      assertEquals("原活动", background(repo::load).event("edited").title);
      assertTrue(background(repo::load).alarms.isEmpty());
    }
  }

  @Test
  public void outdoorTitleEditIsOfflineButTimeEditRequiresWeather() throws Exception {
    Event event = new Event("run", "跑步", "操场", at(18, 0), at(18, 30), 0, 0);
    event.origin = new Origin();
    event.origin.weather = true;
    event.origin.city = "北京";
    event.origin.latitude = 40;
    event.origin.longitude = 116;
    background(
        () -> {
          State s = repo.load();
          s.events.add(event);
          repo.save(s, s.revision, false);
          return null;
        });
    try (ActivityController<MainActivity> screen =
        Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      a.findViewById(R.id.calendarTab).performClick();
      a.findViewById(R.id.nextDay).performClick();
      openEvent(a, "跑步");
      AlertDialog first = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      field(first.getWindow().getDecorView(), ScheduleForm.TITLE).setText("慢跑");
      first.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("离线改名未保存", () -> !first.isShowing());
      assertEquals(0, ModelTransport.weatherAttempts);
      openEvent(a, "慢跑");
      AlertDialog second = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
      View editor = second.getWindow().getDecorView();
      field(editor, ScheduleForm.START).setText(day + " 19:00");
      field(editor, ScheduleForm.END).setText(day + " 19:30");
      second.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until(
          "天气失败未提示",
          () ->
              contains(editor, "等待天气服务回复超时")
                  && second.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
      assertEquals(1, ModelTransport.weatherAttempts);
      assertEquals(0, ModelTransport.requests.size());
      assertEquals(at(18, 0), background(repo::load).event("run").start);
      assertEquals(day + " 19:00", field(editor, ScheduleForm.START).getText().toString());
    }
  }

  private void readingSlot(boolean duplicate) throws Exception {
    background(
        () -> {
          State s = repo.load();
          s.events.add(new Event("old", "提醒自测", "本机", at(16, 18), at(16, 21), 0, 1));
          if (duplicate)
            s.events.add(new Event("other", "提醒自测", "本机", at(20, 0), at(20, 10), 0, 1));
          repo.save(s, s.revision, false);
          Secretary.Memory m = new Secretary.Memory();
          m.selectedFrom = at(16, 31);
          m.selectedUntil = at(18, 0);
          new Settings(RuntimeEnvironment.getApplication())
              .set("secretary-memory-v1", new Gson().toJson(m));
          return null;
        });
  }

  @Test
  public void offlineReadingAndPriorityChangeNeedOneExplicitConfirmation() throws Exception {
    readingSlot(false);
    new Settings(RuntimeEnvironment.getApplication()).set("modelConfig", "");
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "16：30开始读论文，大概1个小时");
      until("应给出邻近可用时间", () -> contains(root, "16:31–17:31") && button(root, "重新规划") != null);
      send(a, "优先读论文，删除提醒自测");
      until("应显示取消与新增预览", () -> button(root, "确认取消并保存新安排") != null);
      assertEquals(day + " 16:30", field(root, ScheduleForm.START).getText().toString());
      send(a, "好的");
      assertTrue(contains(root, "请在卡片上核对"));
      assertTrue(background(repo::load).event("old").active());
      button(root, "确认取消并保存新安排").performClick();
      until("应同时保存两项变更", () -> contains(root, "新安排已保存"));
      State saved = background(repo::load);
      assertTrue(saved.event("old").cancelled);
      assertEquals(2, saved.events.size());
      assertEquals("读论文", saved.events.get(1).title);
      assertEquals(at(16, 30), saved.events.get(1).start);
      assertEquals(at(17, 30), saved.events.get(1).end);
      assertTrue(ModelTransport.requests.isEmpty());
    }
  }

  @Test
  public void replanSelectsFreshAlternativesInsteadOfRetryingTheSameModelRequest()
      throws Exception {
    readingSlot(false);
    ModelTransport.replies.add(
        "{\"intent\":\"schedule\",\"reply\":\"先看安排\",\"tasks\":[{\"title\":\"读论文\",\"minutes\":60,\"start\":\""
            + day
            + " 16:30\"}]}");
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "16:30开始读论文，大概1个小时");
      until("应显示备选时间", () -> contains(root, "16:31–17:31") && button(root, "重新规划") != null);
      button(root, "重新规划").performClick();
      until("应能选择备选方案", () -> button(root, "就这样安排") != null);
      assertEquals(day + " 16:31", field(root, ScheduleForm.START).getText().toString());
      button(root, "重新规划").performClick();
      until("应换个时间", () -> button(root, "就这样安排") != null);
      assertEquals(day + " 17:00", field(root, ScheduleForm.START).getText().toString());
      assertTrue(contains(root, "17:00–18:00"));
      field(root, ScheduleForm.LOCATION).setText("自习室");
      send(a, "缩短到45分钟");
      until("应保留更改的地点与开始时间", () -> button(root, "就这样安排") != null);
      assertEquals("自习室", field(root, ScheduleForm.LOCATION).getText().toString());
      assertEquals(day + " 17:45", field(root, ScheduleForm.END).getText().toString());
      send(a, "改到晚上七点");
      until("明确改口应释放过时的空档", () -> button(root, "就这样安排") != null);
      assertEquals(day + " 19:00", field(root, ScheduleForm.START).getText().toString());
      assertEquals(day + " 19:45", field(root, ScheduleForm.END).getText().toString());
      assertEquals("自习室", field(root, ScheduleForm.LOCATION).getText().toString());
      assertTrue(background(repo::load).event("old").active());
      assertEquals(1, ModelTransport.requests.size());
      assertFalse(ModelTransport.requests.toString().contains("提醒自测"));
    }
  }

  @Test
  public void duplicateNamesNeedDisambiguationAndCanBeKept() throws Exception {
    readingSlot(true);
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "删除提醒自测");
      assertTrue(contains(root, "你想取消哪一次"));
      assertNull(button(root, "确认取消这项日程"));
      button(root, "提醒自测 · " + day + " 20:00–20:10 · 本机").performClick();
      until("应先显示取消预览", () -> button(root, "确认取消这项日程") != null);
      button(root, "保留原日程").performClick();
      assertTrue(background(repo::load).event("other").active());
      assertTrue(background(repo::load).event("old").active());
      assertTrue(ModelTransport.requests.isEmpty());
    }
  }

  @Test
  public void acceptingSuggestedTimeOpensDraftAndRepeatedReplansDoNotCycle() throws Exception {
    readingSlot(false);
    new Settings(RuntimeEnvironment.getApplication()).set("modelConfig", "");
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a = screen.get();
      ready(a);
      View root = a.findViewById(android.R.id.content);
      send(a, "16:30 开始读论文，1小时");
      until("应解释一分钟的偏差", () -> contains(root, "推迟 1 分钟") && button(root, "重新规划") != null);
      send(a, "可以");
      until("应打开推荐方案的确认卡", () -> button(root, "就这样安排") != null);
      assertEquals(day + " 16:31", field(root, ScheduleForm.START).getText().toString());
      Set<String> starts = new HashSet<>();
      for (int i = 0; i < 3; i++) {
        assertTrue(starts.add(field(root, ScheduleForm.START).getText().toString()));
        if (i < 2) {
          button(root, "重新规划").performClick();
          until("应显示下一个不同的时间", () -> button(root, "就这样安排") != null);
        }
      }
      assertEquals(1, background(repo::load).events.size());
      assertTrue(ModelTransport.requests.isEmpty());
    }
  }
}
