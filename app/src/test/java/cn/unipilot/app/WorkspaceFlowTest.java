package cn.unipilot.app;

import static cn.unipilot.app.SecretaryChatTest.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Model.Window;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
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
public class WorkspaceFlowTest {
  Repository repo;
  ActivityController<MainActivity> screen;
  MainActivity a;
  View root;
  final String due = Time.today().plusDays(6) + " 21:00";

  @Before
  public void setup() throws Exception {
    new SecretaryChatTest().setup();
    Context app = RuntimeEnvironment.getApplication();
    app.getSharedPreferences("voice", Context.MODE_PRIVATE).edit().clear().commit();
    repo = Repository.get(app);
    screen = Robolectric.buildActivity(MainActivity.class).setup();
    a = screen.get();
    root = a.findViewById(android.R.id.content);
    until("载入失败", () -> a.findViewById(R.id.sendMessage).isEnabled());
  }

  @After
  public void close() {
    if (screen != null) screen.close();
  }

  void click(int id) {
    a.findViewById(id).performClick();
  }

  void click(String label) {
    Button b = button(root, label);
    assertNotNull(label, b);
    assertTrue(b.isEnabled());
    b.performClick();
  }

  AlertDialog dialog() {
    return getLatestAlertDialog();
  }

  View content() {
    return dialog().getWindow().getDecorView();
  }

  EditText field(String label) {
    for (EditText t : all(content(), EditText.class))
      if (label.equals(t.getContentDescription())) return t;
    throw new AssertionError(label);
  }

  void ok() {
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
  }

  void send(String text) {
    ((EditText) a.findViewById(R.id.composer)).setText(text);
    click(R.id.sendMessage);
  }

  void pick(int request, byte[] data) {
    Uri uri = Uri.parse("content://testing/selected-" + request);
    shadowOf(a.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(data));
    a.onActivityResult(request, Activity.RESULT_OK, new Intent().setData(uri));
  }

  @Test
  public void fourDestinationsAndPlusKeepChatAndCalendarFunctional() throws Exception {
    EditText composer = a.findViewById(R.id.composer);
    composer.setText("未发送的草稿");
    assertEquals("助理", ((Button) a.findViewById(R.id.chatTab)).getText().toString());
    click(R.id.addAttachment);
    assertEquals(View.VISIBLE, a.findViewById(R.id.attachmentPanel).getVisibility());
    click(R.id.pickImage);
    Intent image = shadowOf(a).getNextStartedActivity();
    assertEquals(Intent.ACTION_OPEN_DOCUMENT, image.getAction());
    assertEquals("image/*", image.getType());
    click(R.id.addAttachment);
    click(R.id.pickCourses);
    Intent course = shadowOf(a).getNextStartedActivity();
    assertEquals(TimetableActivity.class.getName(), course.getComponent().getClassName());
    assertTrue(course.getBooleanExtra("pick", false));
    click(R.id.tasksTab);
    assertEquals(View.VISIBLE, a.findViewById(R.id.tasksPage).getVisibility());
    assertTrue(contains(root, "今日待办"));
    assertTrue(contains(root, "长期任务"));
    click(R.id.calendarTab);
    assertEquals(View.VISIBLE, a.findViewById(R.id.calendarPage).getVisibility());
    click(R.id.nextDay);
    assertTrue(contains(a.findViewById(R.id.calendarTimeline), "空闲"));
    click(R.id.preferencesTab);
    assertEquals(View.VISIBLE, a.findViewById(R.id.preferencesPage).getVisibility());
    click("模型设置");
    Intent config = shadowOf(a).getNextStartedActivity();
    assertTrue(config.getBooleanExtra("configureModel", false));
    click("安全中心");
    assertTrue(contains(content(), "麦克风"));
    ok();
    click("操作日志");
    assertTrue(contains(content(), "暂无操作记录"));
    ok();
    click("语音输入");
    assertEquals(0, dialog().getListView().getCheckedItemPosition());
    dialog().dismiss();
    click(R.id.chatTab);
    assertEquals("未发送的草稿", composer.getText().toString());
    assertTrue(ModelTransport.requests.isEmpty());
  }

  @Test
  public void calendarFreeSlotsExcludeMealsAndCourseCommuteAndTwoTasksKeepTransition()
      throws Exception {
    java.time.LocalDate tomorrow = Time.today().plusDays(1);
    background(
        () -> {
          State s = repo.load();
          Event course =
              new Event(
                  "course", "高数课程", "教学楼", Time.at(tomorrow, 8, 0), Time.at(tomorrow, 9, 0), 0, 0);
          course.origin = new Origin();
          course.origin.source = "AI课表导入";
          course.origin.group = "timetable";
          s.events.add(course);
          repo.save(s, s.revision, false);
          return null;
        });
    click(R.id.calendarTab);
    click(R.id.nextDay);
    until("课程未刷新到日程页", () -> contains(a.findViewById(R.id.calendarTimeline), "高数课程"));
    View timeline = a.findViewById(R.id.calendarTimeline);
    assertTrue(contains(timeline, "午餐预留"));
    assertTrue(contains(timeline, "晚餐预留"));
    assertTrue(contains(timeline, "通勤"));
    for (View v : all(timeline, View.class)) {
      String label = String.valueOf(v.getContentDescription());
      if (!label.startsWith("空闲 ")) continue;
      String[] parts = label.substring(3).split(" 至 ");
      long from = Time.parse(parts[0]),
          until = Time.parse(parts[0].substring(0, 10) + " " + parts[1]);
      assertTrue(ScheduleRules.meals(from, until).isEmpty());
      assertFalse(
          new Window(from, until)
              .overlaps(new Window(Time.at(tomorrow, 7, 50), Time.at(tomorrow, 9, 10))));
    }
    JsonArray items = new JsonArray();
    for (String name : Arrays.asList("复习高数", "完成实验")) {
      JsonObject item = new JsonObject();
      item.addProperty("title", name);
      item.addProperty("date", tomorrow.toString());
      item.addProperty("from", tomorrow + " 09:00");
      item.addProperty("until", tomorrow + " 12:00");
      item.addProperty("minutes", 45);
      items.add(item);
    }
    JsonObject response = new JsonObject();
    response.addProperty("reply", "我给两件事之间留出休息和切换时间。");
    response.addProperty("intent", "schedule");
    response.add("tasks", items);
    ModelTransport.replies.add(response.toString());
    click(R.id.chatTab);
    send("明早复习高数和做实验各四十五分钟");
    until("未出现建议", () -> button(root, "就这样安排") != null);
    assertEquals(1, background(repo::load).events.size());
    click("就这样安排");
    until("未保存", () -> contains(root, "安排好了") && a.findViewById(R.id.sendMessage).isEnabled());
    State saved = background(repo::load);
    List<Event> tasks = new ArrayList<>();
    for (Event e : saved.events) if (!ScheduleRules.course(e)) tasks.add(e);
    tasks.sort(Comparator.comparingLong(e -> e.start));
    assertEquals(2, tasks.size());
    assertEquals(Time.at(tomorrow, 9, 10), tasks.get(0).start);
    assertEquals(10, tasks.get(1).start - tasks.get(0).end);
    assertEquals(90, tasks.stream().mapToLong(e -> e.end - e.start).sum());
    assertEquals(2, saved.alarms.size());
  }

  @Test
  public void directPlanPreviewIsLocalAndProgressSurvivesRestart() throws Exception {
    click(R.id.tasksTab);
    click("主动规划任务");
    assertEquals(View.VISIBLE, a.findViewById(R.id.chatPage).getVisibility());
    assertTrue(contains(root, "什么时候前完成"));
    ModelTransport.replies.add(projectReply("复习高数", 240, due, "梳理重点", "练习解题", "限时自测", "错题回顾"));
    send("请帮我在" + due + "前复习高数，预计四小时");
    until("未生成任务卡片", () -> button(root, "就这样安排") != null);
    assertTrue(contains(root, "预计 240 分钟"));
    assertTrue(contains(root, "截止"));
    assertTrue(background(repo::load).events.isEmpty());
    assertTrue(background(repo::load).alarms.isEmpty());
    click("就这样安排");
    until("未保存计划", () -> contains(root, "安排好了"));
    click(R.id.tasksTab);
    until(
        "计划未写入",
        () -> contains(root, "已完成 0 / 4 步") && a.findViewById(R.id.sendMessage).isEnabled());
    State saved = background(repo::load);
    assertEquals(4, saved.events.size());
    assertEquals(4, saved.alarms.size());
    assertEquals(1, ModelTransport.requests.size());
    assertEquals(
        2,
        saved.events.stream().map(e -> Time.format(e.start).substring(0, 10)).distinct().count());
    View card = a.findViewById(R.id.tasksContent);
    for (View v : all(card, View.class))
      if ("查看任务 复习高数".equals(v.getContentDescription())) {
        v.performClick();
        break;
      }
    button(content(), "完成").performClick();
    until("进度未刷新", () -> contains(root, "已完成 1 / 4 步"));
    State progressed = background(repo::load);
    assertEquals(1, progressed.events.stream().filter(e -> e.done).count());
    assertEquals(
        3,
        progressed.alarms.stream()
            .filter(v -> Planner.reminderIsCurrent(progressed, v.eventId, v.version))
            .count());
    screen.close();
    screen = Robolectric.buildActivity(MainActivity.class).setup();
    a = screen.get();
    until("重启后未载入", () -> a.findViewById(R.id.sendMessage).isEnabled());
    click(R.id.tasksTab);
    assertTrue(contains(a.findViewById(R.id.tasksContent), "已完成 1 / 4 步"));
    click(R.id.preferencesTab);
    button(a.findViewById(R.id.preferencesContent), "操作日志").performClick();
    assertTrue(contains(content(), "完成「复习高数"));
  }

  @Test
  public void importMultiplePlansAndFixBadRowsBeforeCommit() throws Exception {
    click(R.id.tasksTab);
    click("导入任务计划");
    shadowOf(dialog()).clickOnItem(1);
    String csv = "任务名称,截止时间,预计分钟\n复习高数," + due + ",180\n操作系统实验,明天,90";
    field("任务计划").setText(csv);
    ok();
    assertNotNull(field("任务计划").getError());
    assertTrue(background(repo::load).events.isEmpty());
    field("任务计划").setText(csv.replace("明天", Time.today().plusDays(2) + " 20:00"));
    ok();
    assertTrue(contains(content(), "高优先级"));
    assertTrue(contains(content(), "实现核心功能"));
    ok();
    until(
        "导入后未展示",
        () ->
            a.findViewById(R.id.tasksPage).getVisibility() == View.VISIBLE
                && contains(root, "进行中的长期任务  2"));
    State saved = background(repo::load);
    assertEquals("操作系统实验", ProjectPlanner.ongoing(saved).get(0).title);
    assertEquals(270, saved.events.stream().mapToLong(e -> e.end - e.start).sum());
    assertEquals(saved.events.size(), saved.alarms.size());
    assertTrue(ModelTransport.requests.isEmpty());
  }

  String projectReply(String title, int minutes, String deadline, String... steps) {
    JsonObject item = new JsonObject();
    item.addProperty("title", title);
    item.addProperty("longTerm", true);
    item.addProperty("minutes", minutes);
    item.addProperty("deadline", deadline);
    item.add("steps", new Gson().toJsonTree(steps));
    JsonObject reply = new JsonObject();
    reply.addProperty("reply", deadline.isEmpty() ? "这个任务要在什么时候前完成？" : "已整理好，确认卡片后加入日程。");
    reply.addProperty("intent", deadline.isEmpty() ? "chat" : "schedule");
    JsonArray tasks = new JsonArray();
    tasks.add(item);
    reply.add("tasks", tasks);
    return reply.toString();
  }

  @Test
  public void backgroundFileOnlyShowsNameAndRetainsHiddenContextUntilConfirmation()
      throws Exception {
    String source = "文件正文唯一标记。操作系统实验要求设计调度算法，编码实现、测试并整理报告，预计三小时。" + "这是附录参考材料。".repeat(1800);
    ModelTransport.replies.add("{\"reply\":\"这个任务要在什么时候前完成？\",\"intent\":\"chat\",\"tasks\":[]}");
    click(R.id.addAttachment);
    click(R.id.pickFile);
    assertEquals(Intent.ACTION_OPEN_DOCUMENT, shadowOf(a).getNextStartedActivity().getAction());
    pick(ChatAttachment.FILE, source.getBytes(StandardCharsets.UTF_8));
    until("未后台理解", () -> contains(root, "什么时候前完成") && a.findViewById(R.id.sendMessage).isEnabled());
    assertFalse(contains(root, "文件正文唯一标记"));
    assertFalse(contains(root, "待发送片段"));
    assertEquals("", ((EditText) a.findViewById(R.id.composer)).getText().toString());
    assertTrue(contains(root, "[文件]"));
    assertTrue(ModelTransport.requests.get(0).toString().contains(source));
    assertTrue(background(repo::load).events.isEmpty());
    screen.close();
    screen = Robolectric.buildActivity(MainActivity.class).setup();
    a = screen.get();
    root = a.findViewById(android.R.id.content);
    until("重开后未载入", () -> a.findViewById(R.id.sendMessage).isEnabled());
    assertFalse(contains(root, "文件正文唯一标记"));
    ModelTransport.replies.add(projectReply("操作系统实验", 180, due, "分析算法", "编码实现", "整理报告"));
    send("截止" + due);
    until("未生成长期任务卡片", () -> button(root, "就这样安排") != null);
    assertTrue(ModelTransport.requests.get(1).toString().contains(source));
    assertTrue(contains(root, "预计 180 分钟 · 3 个子任务"));
    assertFalse(contains(root, "编码实现"));
    assertTrue(background(repo::load).alarms.isEmpty());
    click("查看 3 个子任务");
    assertTrue(contains(root, "编码实现"));
    click("就这样安排");
    until("未写入计划", () -> contains(root, "安排好了"));
    State saved = background(repo::load);
    assertEquals(3, saved.events.size());
    assertEquals(3, saved.alarms.size());
    assertEquals(1, ProjectPlanner.ongoing(saved).size());
    ModelTransport.replies.add("{\"reply\":\"你好\",\"intent\":\"chat\"}");
    send("你好");
    until(
        "后续对话未响应",
        () -> ModelTransport.requests.size() == 3 && a.findViewById(R.id.sendMessage).isEnabled());
    assertFalse(ModelTransport.requests.get(2).toString().contains(source));
    background(() -> null);
    Secretary.Memory memory =
        new Gson().fromJson(new Settings(a).get("secretary-memory-v1"), Secretary.Memory.class);
    assertNull(memory.document);
    assertTrue(memory.messages.stream().noneMatch(m -> m.text.contains(source)));
  }

  @Test
  public void realPdfUploadStaysInBackgroundAndOnlyAsksForDeadline() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (com.tom_roush.pdfbox.pdmodel.PDDocument doc =
        new com.tom_roush.pdfbox.pdmodel.PDDocument()) {
      com.tom_roush.pdfbox.pdmodel.PDPage page = new com.tom_roush.pdfbox.pdmodel.PDPage();
      doc.addPage(page);
      try (com.tom_roush.pdfbox.pdmodel.PDPageContentStream writer =
          new com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
        writer.beginText();
        writer.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12);
        writer.newLineAtOffset(40, 600);
        writer.showText("STUDY_DOC_PRIVATE Operating Systems Lab, coding and testing, 3 hours.");
        writer.endText();
      }
      doc.save(bytes);
    }
    ModelTransport.replies.add(projectReply("操作系统实验", 180, "", "分析算法", "编写代码", "测试"));
    pick(ChatAttachment.FILE, bytes.toByteArray());
    until(
        "PDF未被理解", () -> contains(root, "什么时候前完成") && a.findViewById(R.id.sendMessage).isEnabled());
    assertFalse(contains(root, "STUDY_DOC_PRIVATE"));
    assertEquals("", ((EditText) a.findViewById(R.id.composer)).getText().toString());
    assertTrue(ModelTransport.requests.get(0).toString().contains("STUDY_DOC_PRIVATE"));
    assertTrue(background(repo::load).events.isEmpty());
  }

  @Test
  public void unreadableAndOverlongFilesHaveShortErrorsWithoutCallingModel() throws Exception {
    pick(ChatAttachment.FILE, new byte[] {0, 1, 2, 3});
    until("读取失败未结束", () -> a.findViewById(R.id.sendMessage).isEnabled() && contains(root, "UTF-8"));
    assertTrue(ModelTransport.requests.isEmpty());
    pick(ChatAttachment.FILE, ("任务要求" + "文".repeat(60001)).getBytes(StandardCharsets.UTF_8));
    until("长文件未返回", () -> a.findViewById(R.id.sendMessage).isEnabled() && contains(root, "六万字"));
    assertTrue(ModelTransport.requests.isEmpty());
    assertTrue(background(repo::load).events.isEmpty());
  }

  @Test
  public void exportSyntheticDocumentConversationForModelVerification() throws Exception {
    Secretary.Memory memory = new Secretary.Memory();
    memory.document =
        new Secretary.Document(
            "期末学习计划.txt", "目标是准备期末考试。先理解和推导数学定理，完成配套例题，再记忆背诵定义和公式。预计总用时四小时。文件没有写截止日期。");
    memory.messages.add(new Secretary.Message("user", "[文件] 期末学习计划.txt", false));
    JsonObject request = SecretaryCloud.body("test-model", memory, Time.parse("2026-12-18 15:00"));
    assertTrue(request.getAsJsonArray("messages").toString().contains("文件没有写截止日期"));
    assertEquals("[文件] 期末学习计划.txt", memory.messages.get(0).text);
    Path path = Paths.get("build/reports/document-live-request.json");
    Files.createDirectories(path.getParent());
    Files.write(path, request.toString().getBytes(StandardCharsets.UTF_8));
  }

  @Test
  public void failedDocumentRequestRetriesWithoutReuploadingOrDuplicatingFileBubble()
      throws Exception {
    ModelTransport.replies.add("TIMEOUT");
    pick(ChatAttachment.PLAN, "任务要求只在附件里出现。编码并测试。".getBytes(StandardCharsets.UTF_8));
    until("未出现重试", () -> button(root, "重试") != null);
    assertFalse(contains(root, "任务要求只在附件里出现"));
    ModelTransport.replies.add(projectReply("编程任务", 120, due, "设计代码", "实现与测试"));
    click("重试");
    until("重试后未生成任务卡片", () -> button(root, "就这样安排") != null);
    assertTrue(ModelTransport.requests.get(1).toString().contains("任务要求只在附件里出现"));
    assertEquals(
        1,
        all(root, TextView.class).stream()
            .filter(t -> t.getText().toString().startsWith("[文件]"))
            .count());
    assertTrue(background(repo::load).events.isEmpty());
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void attachedImageIsOnlySentOnExplicitMessageAndNeverReplayed() throws Exception {
    Bitmap bitmap = Bitmap.createBitmap(2600, 400, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(android.graphics.Color.WHITE);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
    byte[] bytes = out.toByteArray();
    assertTrue(ChatAttachment.decode(bytes).image.getWidth() <= 2048);
    pick(ChatAttachment.IMAGE, bytes);
    until("未加载图片", () -> a.findViewById(R.id.imageTray).getVisibility() == View.VISIBLE);
    assertTrue(ModelTransport.requests.isEmpty());
    click(R.id.removeImage);
    assertEquals(View.GONE, a.findViewById(R.id.imageTray).getVisibility());
    pick(ChatAttachment.IMAGE, bytes);
    until("无法重新选图", () -> a.findViewById(R.id.imageTray).getVisibility() == View.VISIBLE);
    ModelTransport.replies.add("{\"reply\":\"我看到了图片\",\"intent\":\"chat\"}");
    send("从图中提取任务");
    until("图像未收到", () -> contains(root, "我看到了图片"));
    JsonArray parts =
        ModelTransport.requests
            .get(0)
            .getAsJsonArray("messages")
            .get(1)
            .getAsJsonObject()
            .getAsJsonArray("content");
    assertEquals(2, parts.size());
    assertEquals("image_url", parts.get(1).getAsJsonObject().get("type").getAsString());
    assertTrue(
        parts
            .get(1)
            .getAsJsonObject()
            .getAsJsonObject("image_url")
            .get("url")
            .getAsString()
            .startsWith("data:image/jpeg;base64,"));
    ModelTransport.replies.add("{\"reply\":\"已了解补充信息\",\"intent\":\"chat\"}");
    send("再补半小时");
    until("未收到后续回复", () -> contains(root, "已了解补充信息"));
    assertFalse(ModelTransport.requests.get(1).toString().contains("base64"));
    assertFalse(new Settings(a).get("secretary-memory-v1").contains("base64"));
  }

  @Test
  public void conversationalMultiDayGoalAsksForDeadlineThenUsesEditableCards() throws Exception {
    JsonObject item = new JsonObject();
    item.addProperty("title", "完成操作系统实验");
    item.addProperty("minutes", 180);
    item.addProperty("longTerm", true);
    JsonObject response = new JsonObject();
    response.addProperty("reply", "我来分天安排");
    response.addProperty("intent", "schedule");
    JsonArray items = new JsonArray();
    items.add(item);
    response.add("tasks", items);
    ModelTransport.replies.add(response.toString());
    send("分几天做操作系统实验");
    until("未追问截止时间", () -> contains(root, "截止日期和时间"));
    assertNull(button(root, "就这样安排"));
    item.addProperty("deadline", due);
    JsonArray steps = new JsonArray();
    for (String step : new String[] {"设计进程调度", "编码实现", "测试和整理报告"}) steps.add(step);
    item.add("steps", steps);
    ModelTransport.replies.add(response.toString());
    send("在" + due + "前完成");
    until("未生成可编辑分日卡", () -> button(root, "就这样安排") != null);
    assertTrue(contains(root, "预计 180 分钟"));
    assertFalse(contains(root, "设计进程调度"));
    click("查看 3 个子任务");
    TextView row =
        all(a.findViewById(R.id.chatMessages), TextView.class).stream()
            .filter(v -> v.getText().toString().endsWith("设计进程调度"))
            .findFirst()
            .get();
    ((View) row.getParent()).performClick();
    field("日程名称").setText("检查进程调度策略");
    ok();
    assertTrue(contains(root, "检查进程调度策略"));
    assertTrue(background(repo::load).events.isEmpty());
    click("就这样安排");
    until("未确认分日任务", () -> contains(root, "安排好了"));
    click(R.id.tasksTab);
    assertTrue(contains(root, "已完成 0 / 3 步"));
    assertEquals(3, background(repo::load).events.size());
    assertTrue(background(repo::load).events.stream().anyMatch(e -> e.title.equals("检查进程调度策略")));
    assertEquals(2, ModelTransport.requests.size());
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "w393dp-h851dp-mdpi")
  public void missedTopicStaysLocalUntilConfirmedAndRemainderReplacesTheOldSession()
      throws Exception {
    long now = Time.now();
    Event old = new Event("sorting", "排序算法", "", now - 120, now, 0, 0);
    old.origin = new Origin();
    old.origin.project = "数据结构期末复习";
    old.origin.group = "ds";
    old.origin.exam = true;
    old.origin.projectTask = true;
    old.origin.order = old.origin.total = 1;
    old.origin.lead = 10;
    old.origin.deadline = Time.parse(due);
    background(
        () ->
            repo.mutate(
                repo.load().revision,
                s -> {
                  s.events.add(old);
                  s.alarms.add(new Alarm(old.id, old.version, old.reminderAt()));
                }));
    click(R.id.tasksTab);
    until("未加载任务", () -> contains(root, "数据结构期末复习"));
    for (View v : all(a.findViewById(R.id.tasksContent), View.class))
      if ("查看任务 数据结构期末复习".equals(v.getContentDescription())) {
        v.performClick();
        break;
      }
    button(content(), "补排").performClick();
    assertTrue(contains(root, "还要补多久"));
    send("还剩40分钟");
    until("未生成补排卡片", () -> contains(root, "确认补排"));
    capture(a, "recovery");
    assertTrue(contains(root, "考前机动"));
    assertEquals(1, background(repo::load).event(old.id).version);
    click("取消补排");
    assertEquals(1, background(repo::load).event(old.id).version);
    send("排序算法没学完");
    send("只学了半小时");
    until("没有生成剩余时间", () -> contains(root, "本次调整 90 分钟"));
    click("就这样安排");
    until("补排未保存", () -> contains(root, "已补排"));
    State saved = background(repo::load);
    assertEquals(1, saved.events.size());
    assertEquals(2, saved.event(old.id).version);
    assertEquals(90, ProjectPlanner.ongoing(saved).get(0).remaining);
    assertTrue(saved.event(old.id).reminderAt() > now);
    assertTrue(ModelTransport.requests.isEmpty());
    ModelTransport.replies.add("{\"reply\":\"你好\",\"intent\":\"chat\"}");
    send("你好");
    until("未恢复普通对话", () -> contains(root, "你好") && ModelTransport.requests.size() == 1);
    assertFalse(ModelTransport.requests.get(0).toString().contains("排序算法没学完"));
    assertFalse(ModelTransport.requests.get(0).toString().contains("只学了半小时"));
  }

  @Test
  public void offlineModelCanBePreparedAndDictationNormalizesChineseOnly() throws Exception {
    String path = background(() -> OfflineVoice.prepare(a.getApplicationContext()));
    assertTrue(Files.size(Paths.get(path, "am", "final.mdl")) > 1000000);
    assertEquals(path, OfflineVoice.prepare(a.getApplicationContext()));
    assertEquals("明天下午开会", OfflineVoice.words("{\"text\":\"明天 下午 开会\"}", "text"));
    assertEquals("OS Lab", OfflineVoice.words("{\"partial\":\"OS Lab\"}", "partial"));
    assertTrue(ModelTransport.requests.isEmpty());
  }
}
