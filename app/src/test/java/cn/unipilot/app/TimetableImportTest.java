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
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    shadows = {AndroidFlowTest.EphemeralKey.class, TimetableImportTest.Transport.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class TimetableImportTest {
  @Implements(value = Network.class, isInAndroidSdk = false)
  public static class Transport {
    static Queue<String> replies = new ConcurrentLinkedQueue<>();
    static List<JsonObject> requests = new CopyOnWriteArrayList<>();

    @Implementation
    protected static JsonObject request(
        String endpoint, String method, String token, JsonObject body) {
      requests.add(body.deepCopy());
      String value = replies.remove();
      JsonObject result = new JsonObject(), message = new JsonObject(), choice = new JsonObject();
      JsonArray choices = new JsonArray();
      message.addProperty("content", value);
      choice.add("message", message);
      choices.add(choice);
      result.add("choices", choices);
      return result;
    }
  }

  static final String SOURCE =
      "【星期一】\n"
          + "[x92 y97]2-4\n"
          + "[x154 y97]课程甲\n"
          + "[x356 y97]周数:1-2周/场地:教学楼A101\n"
          + "【星期三】\n"
          + "[x92 y150]11-13\n"
          + "[x154 y150]课程乙\n"
          + "[x356 y150]周数:第1周/场地:实验楼/备注18:00-21:00";
  static final String RESPONSE =
      "{\"semester\":\"测试学期\",\"courses\":[{\"title\":\"课程甲\",\"weekday\":1,\"period\":\"2-4\",\"weeks\":\"1-2\",\"weeks_evidence\":\"1-2周\",\"location\":\"教学楼A101\"},{\"title\":\"课程乙\",\"weekday\":3,\"period\":\"11-13\",\"weeks\":\"1\",\"weeks_evidence\":\"第1周\",\"location\":\"实验楼\",\"start\":\"18:00\",\"end\":\"21:00\"}],\"section_times\":[],\"warnings\":[]}";
  Repository repo;
  final LocalDate first =
      Time.today().plusWeeks(3).with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));

  static <T> T background(Callable<T> task) throws Exception {
    return UniPilotApp.WORK.submit(task).get(15, TimeUnit.SECONDS);
  }

  static <T extends View> List<T> all(View root, Class<T> kind) {
    List<T> views = new ArrayList<>();
    if (kind.isInstance(root)) views.add(kind.cast(root));
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) views.addAll(all(group.getChildAt(i), kind));
    }
    return views;
  }

  static Button button(View root, String title) {
    for (Button b : all(root, Button.class)) if (title.contentEquals(b.getText())) return b;
    return null;
  }

  static void until(String reason, BooleanSupplier check) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
    do {
      shadowOf(Looper.getMainLooper()).idle();
      if (check.getAsBoolean()) return;
      Thread.sleep(15);
    } while (System.nanoTime() < end);
    fail(reason);
  }

  @Before
  public void prepare() throws Exception {
    Context c = RuntimeEnvironment.getApplication();
    repo = Repository.get(c);
    c.getSharedPreferences("private_settings", Context.MODE_PRIVATE).edit().clear().commit();
    new Settings(c).model(new Settings.ModelConfig("https://model.example/v1", "test", "test-key"));
    background(
        () -> {
          State old = repo.load();
          Reminders.cancelAll(c, old);
          repo.save(new State(), old.revision, false);
          return null;
        });
    Transport.replies.clear();
    Transport.requests.clear();
    shadowOf(c.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
    org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true);
  }

  @Test
  public void explicitAiApprovalBellCompletionPreviewAndAtomicImport() throws Exception {
    Transport.replies.add(RESPONSE);
    Transport.replies.add(
        "{\"section_times\":[{\"period\":\"2-4\",\"start\":\"08:50\",\"end\":\"11:25\"}]}");
    try (ActivityController<TimetableActivity> screen =
        Robolectric.buildActivity(TimetableActivity.class).setup()) {
      TimetableActivity a = screen.get();
      a.reviewSource(SOURCE);
      View root = a.findViewById(android.R.id.content);
      assertTrue(Transport.requests.isEmpty());
      button(root, "AI 理解课表").performClick();
      until("没有显示规则", () -> button(root, "预览实际课次") != null);
      List<EditText> inputs = all(root, EditText.class);
      assertTrue(inputs.get(0).getText().toString().isEmpty());
      assertTrue(inputs.get(1).getText().toString().isEmpty());
      button(root, "预览实际课次").performClick();
      shadowOf(Looper.getMainLooper()).idle();
      AlertDialog missing = ShadowAlertDialog.getLatestAlertDialog();
      assertTrue(shadowOf(missing).getMessage().toString().contains("第一教学周"));
      missing.dismiss();
      inputs.get(0).setText(first.toString());
      inputs.get(inputs.size() - 1).setText("学校作息，第2节8:50开始，第4节11:25结束。");
      button(root, "AI 补齐作息").performClick();
      until(
          "未从作息补齐时间",
          () ->
              "08:50".equals(inputs.get(1).getText().toString())
                  && button(root, "预览实际课次").isEnabled());
      assertEquals("11:25", inputs.get(2).getText().toString());
      assertTrue(background(repo::load).events.isEmpty());
      button(root, "预览实际课次").performClick();
      until(
          "没有生成实际课次",
          () -> {
            AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
            return d != null && "确认导入课程".contentEquals(shadowOf(d).getTitle());
          });
      AlertDialog preview = ShadowAlertDialog.getLatestAlertDialog();
      assertTrue(shadowOf(preview).getMessage().toString().contains("可导入 3 次"));
      assertTrue(background(repo::load).events.isEmpty());
      preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      until("课程没有一次保存", a::isFinishing);
      State saved = background(repo::load);
      assertEquals(3, saved.events.size());
      assertEquals(3, saved.alarms.size());
      assertEquals(2, Transport.requests.size());
      Event night = saved.events.stream().filter(e -> e.title.equals("课程乙")).findFirst().get();
      assertEquals("18:00", Time.clock(night.start));
      assertEquals("21:00", Time.clock(night.end));
      Timetable.Proposal p = Timetable.parse(RESPONSE, SOURCE);
      assertTrue(
          Timetable.expand(
                  p,
                  new LinkedHashSet<>(Arrays.asList(0, 1)),
                  first.toString(),
                  Collections.singletonList(new Timetable.Bell("2-4", "08:50", "11:25")),
                  saved,
                  false,
                  Time.now())
              .events
              .isEmpty());
      assertTrue(shadowOf(a).getNextStartedActivity().getBooleanExtra("showCalendar", false));
    }
  }

  @Test
  public void actualAnonymousModelResponseKeepsAllWeekdayGroups() throws Exception {
    String source, response;
    try (java.io.InputStream in =
        getClass().getResourceAsStream("/timetable-anonymous-layout.txt")) {
      source = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
    try (java.io.InputStream in =
        getClass().getResourceAsStream("/timetable-anonymous-response.json")) {
      response = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
    Timetable.Proposal p = Timetable.parse(response, source);
    assertEquals(11, p.rules.size());
    assertTrue(p.bells.isEmpty());
    Map<String, Set<Integer>> days = new HashMap<>();
    for (Timetable.Rule r : p.rules)
      days.computeIfAbsent(r.title, k -> new HashSet<>()).add(r.weekday);
    assertEquals(Collections.singleton(1), days.get("课程乙"));
    assertEquals(Collections.singleton(4), days.get("课程己"));
    assertEquals(Collections.singleton(4), days.get("课程庚"));
    assertEquals(Collections.singleton(5), days.get("课程辛"));
    assertEquals(new HashSet<>(Arrays.asList(3, 6)), days.get("课程丁"));
  }
}
