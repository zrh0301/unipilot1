package cn.unipilot.app;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public class TimetableActivity extends Activity {
  private static final int PICK = 611;
  private LinearLayout body;
  private TextView status;
  private final List<Button> buttons = new ArrayList<>();
  private EditText source, monday, supplement;
  private Timetable.Proposal proposal;
  private final Set<Integer> selected = new LinkedHashSet<>();
  private final Map<String, EditText[]> clocks = new LinkedHashMap<>();
  private CheckBox past, reminders;
  private boolean busy, alive = true;
  private Repository repo;
  private Settings settings;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    repo = Repository.get(this);
    settings = new Settings(this);
    LinearLayout root = column();
    root.setPadding(dp(18), dp(16), dp(18), dp(8));
    root.setBackgroundColor(Color.rgb(245, 246, 242));
    setContentView(root);
    if (Build.VERSION.SDK_INT >= 30)
      root.setOnApplyWindowInsetsListener(
          (v, insets) -> {
            android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(dp(18), b.top + dp(10), dp(18), b.bottom + dp(8));
            return insets;
          });
    Button back = new Button(this);
    back.setText("‹ 返回对话");
    back.setAllCaps(false);
    back.setOnClickListener(v -> finish());
    root.addView(back);
    text(root, "AI 理解学期课表", 22, true);
    status = text(root, "读取星期、节次和周次，确认后导入实际课次。", 13, false);
    ScrollView scroll = new ScrollView(this);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    body = column();
    scroll.addView(body);
    choose();
    if (getIntent().getData() != null) load(getIntent().getData());
    else if (getIntent().getBooleanExtra("pick", false)) pick();
  }

  @Override
  protected void onDestroy() {
    alive = false;
    super.onDestroy();
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private LinearLayout column() {
    LinearLayout b = new LinearLayout(this);
    b.setOrientation(LinearLayout.VERTICAL);
    return b;
  }

  private TextView text(LinearLayout box, String value, int size, boolean bold) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(Color.rgb(27, 67, 53));
    if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
    t.setPadding(0, dp(6), 0, dp(6));
    box.addView(t);
    return t;
  }

  private EditText field(LinearLayout box, String label, String value, boolean multi) {
    text(box, label, 13, false);
    EditText e = new EditText(this);
    e.setText(value);
    e.setTextSize(15);
    e.setSaveEnabled(false);
    e.setInputType(InputType.TYPE_CLASS_TEXT | (multi ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
    e.setSingleLine(!multi);
    if (multi) {
      e.setMinLines(3);
      e.setMaxLines(8);
    }
    box.addView(e, new LinearLayout.LayoutParams(-1, -2));
    return e;
  }

  private String value(EditText e) {
    return e.getText().toString().trim();
  }

  private Button action(LinearLayout box, String label, Runnable task) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setEnabled(!busy);
    box.addView(b, new LinearLayout.LayoutParams(-1, -2));
    buttons.add(b);
    b.setOnClickListener(
        v -> {
          try {
            task.run();
          } catch (Exception ex) {
            error(ex);
          }
        });
    return b;
  }

  private void error(Exception ex) {
    String message = ex.getMessage();
    if (ex instanceof java.time.DateTimeException)
      message = "请按 yyyy-MM-dd 填写第一周的周一，例如 2026-09-07。";
    if (message == null || message.length() > 300) message = "没有完成这次操作，请核对内容后重试。";
    new AlertDialog.Builder(this)
        .setTitle("还需要核对")
        .setMessage(message)
        .setPositiveButton("返回", null)
        .show();
  }

  private <T> void work(String progress, Callable<T> task, Consumer<T> done) {
    if (busy) return;
    busy = true;
    status.setText(progress);
    for (Button b : buttons) b.setEnabled(false);
    UniPilotApp.WORK.execute(
        () -> {
          try {
            T result = task.call();
            runOnUiThread(
                () -> {
                  if (!alive) return;
                  busy = false;
                  for (Button b : buttons) b.setEnabled(true);
                  status.setText("请核对识别结果，确认前不会写入日程。");
                  try {
                    done.accept(result);
                  } catch (Exception ex) {
                    error(ex);
                  }
                });
          } catch (Exception ex) {
            runOnUiThread(
                () -> {
                  if (!alive) return;
                  busy = false;
                  for (Button b : buttons) b.setEnabled(true);
                  status.setText("课表还没有导入，可以核对后重试。");
                  error(ex);
                });
          }
        });
  }

  private void choose() {
    body.removeAllViews();
    buttons.clear();
    action(body, "选择课表 PDF 或文字文件", this::pick);
    text(body, "支持文字和扫描课表 PDF（最多 6 页）。手机会提取文字和坐标，扫描页请特别核对星期和节次。", 14, false);
  }

  private void pick() {
    Intent request =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(
                Intent.EXTRA_MIME_TYPES,
                new String[] {
                  "application/pdf",
                  "text/plain",
                  "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                });
    try {
      startActivityForResult(request, PICK);
    } catch (ActivityNotFoundException ex) {
      error(new IllegalArgumentException("没有可用的文件选择器。"));
    }
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request == PICK && result == RESULT_OK && data != null) load(data.getData());
  }

  private void load(android.net.Uri uri) {
    work("正在本机提取课表，逐页识别扫描内容", () -> TimetableAi.load(this, uri), this::reviewSource);
  }

  void reviewSource(String extracted) {
    body.removeAllViews();
    buttons.clear();
    text(body, "核对这次交给 AI 的课表", 19, true);
    text(body, "仅发送下面这份课表内容，手机已存的其他日程不附带。坐标用于还原合并单元格。", 14, false);
    source = field(body, "将发送的内容（可以删改）", PrivacyFilter.mask(extracted), true);
    action(
        body,
        "AI 理解课表",
        () -> {
          String approved = value(source);
          work(
              "AI 正在理解星期、周次和备注",
              () -> TimetableAi.extract(settings.model(), approved),
              p -> {
                if (!approved.equals(value(source))) {
                  status.setText("原文已修改，请重新识别。");
                  return;
                }
                proposal = p;
                selected.clear();
                for (int i = 0; i < p.rules.size(); i++) selected.add(i);
                reviewRules();
              });
        });
    action(body, "重新选择文件", this::pick);
  }

  private void reviewRules() {
    body.removeAllViews();
    buttons.clear();
    clocks.clear();
    text(body, "识别到 " + proposal.rules.size() + " 条课程规则", 20, true);
    if (!proposal.semester.isEmpty()) text(body, proposal.semester, 14, false);
    text(body, "学期名称不能确定开学日，节次也不能直接当作钟点。请按校历和学校作息补齐下面两项。", 14, false);
    monday = field(body, "第一教学周的周一（yyyy-MM-dd）", "", false);
    monday.setHint("请按学校校历填写，不使用打印日期");
    for (int i = 0; i < proposal.rules.size(); i++) {
      final int index = i;
      Timetable.Rule r = proposal.rules.get(i);
      CheckBox use = new CheckBox(this);
      use.setText(
          getString(
              R.string.timetable_rule_label,
              r.title,
              r.describe(),
              r.location.isEmpty() ? "" : "\n" + r.location,
              r.start.isEmpty() ? "" : "\n备注明确时间 " + r.start + "–" + r.end));
      use.setTextSize(15);
      use.setChecked(selected.contains(i));
      body.addView(use);
      use.setOnCheckedChangeListener(
          (v, on) -> {
            if (on) selected.add(index);
            else selected.remove(index);
          });
      action(body, "修改这条课程", () -> editRule(index, use));
    }
    text(body, "上课钟点", 18, true);
    for (String period : Timetable.missingPeriods(proposal.rules, Collections.emptyList())) {
      Timetable.Bell known = null;
      for (Timetable.Bell b : proposal.bells) if (b.period.equals(period)) known = b;
      LinearLayout row = new LinearLayout(this);
      row.setGravity(Gravity.CENTER_VERTICAL);
      body.addView(row);
      TextView label = new TextView(this);
      label.setText(getString(R.string.timetable_period_label, period));
      label.setTextSize(14);
      row.addView(label, new LinearLayout.LayoutParams(dp(74), -2));
      EditText start = new EditText(this), end = new EditText(this);
      start.setText(known == null ? "" : known.start);
      end.setText(known == null ? "" : known.end);
      start.setHint("开始 08:50");
      end.setHint("结束 11:25");
      start.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
      end.setInputType(start.getInputType());
      start.setTextSize(14);
      end.setTextSize(14);
      row.addView(start, new LinearLayout.LayoutParams(0, -2, 1));
      row.addView(end, new LinearLayout.LayoutParams(0, -2, 1));
      clocks.put(period, new EditText[] {start, end});
    }
    supplement = field(body, "也可粘贴学校作息，让 AI 补齐钟点", "", true);
    action(
        body,
        "AI 补齐作息",
        () -> {
          String approved = value(supplement);
          if (approved.isEmpty()) throw new IllegalArgumentException("请先提供学校作息，例如各节课的起止时间。");
          List<String> needed = new ArrayList<>(clocks.keySet());
          work(
              "正在读取你提供的学校作息",
              () -> TimetableAi.bells(settings.model(), approved, needed),
              bells -> {
                if (!approved.equals(value(supplement))) return;
                for (Timetable.Bell b : bells) {
                  EditText[] pair = clocks.get(b.period);
                  if (pair != null) {
                    pair[0].setText(b.start);
                    pair[1].setText(b.end);
                  }
                }
                status.setText("已填入有明确依据的时间，请核对其余空项。");
              });
        });
    for (String warning : proposal.warnings) text(body, warning, 13, false);
    past = new CheckBox(this);
    past.setText(R.string.timetable_past);
    body.addView(past);
    reminders = new CheckBox(this);
    reminders.setText(R.string.timetable_reminders);
    reminders.setChecked(true);
    body.addView(reminders);
    action(body, "预览实际课次", this::preview);
  }

  private void editRule(int index, CheckBox label) {
    Timetable.Rule r = proposal.rules.get(index);
    LinearLayout box = column();
    EditText title = field(box, "课程名称", r.title, false),
        weekday = field(box, "星期（周一1至周日7）", "" + r.weekday, false);
    EditText period = field(box, "节次，例如 2-4", r.period, false),
        weeks = field(box, "周次，例如 1-4,7-9,11-14", r.weeks, false);
    EditText place = field(box, "地点", r.location, false),
        start = field(box, "仅本课程明确的开始钟点（可留空）", r.start, false),
        end = field(box, "结束钟点（可留空）", r.end, false);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(box);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("核对课程规则")
            .setView(scroll)
            .setNegativeButton("返回", null)
            .setPositiveButton("保存修改", null)
            .create();
    dialog.setOnShowListener(
        v ->
            dialog
                .getButton(-1)
                .setOnClickListener(
                    w -> {
                      try {
                        int day = Integer.parseInt(value(weekday));
                        if (day < 1 || day > 7 || value(title).isEmpty())
                          throw new IllegalArgumentException("请核对课程名称和星期。");
                        String range = Timetable.period(value(period));
                        Timetable.weeks(value(weeks));
                        if (!value(start).isEmpty() || !value(end).isEmpty())
                          Timetable.times(value(start), value(end));
                        // If the period changes, rebuild the clock fields without dropping typed
                        // values.
                        List<Timetable.Bell> saved = readBells();
                        proposal.bells = saved;
                        r.title = value(title);
                        r.weekday = day;
                        r.period = range;
                        r.weeks = value(weeks);
                        r.location = value(place);
                        r.start = value(start);
                        r.end = value(end);
                        String first = value(monday);
                        boolean include = past.isChecked(), alarm = reminders.isChecked();
                        dialog.dismiss();
                        reviewRules();
                        monday.setText(first);
                        past.setChecked(include);
                        reminders.setChecked(alarm);
                      } catch (Exception ex) {
                        error(ex);
                      }
                    }));
    dialog.show();
  }

  private List<Timetable.Bell> readBells() {
    List<Timetable.Bell> bells = new ArrayList<>();
    for (Map.Entry<String, EditText[]> entry : clocks.entrySet()) {
      String a = value(entry.getValue()[0]), b = value(entry.getValue()[1]);
      if (a.isEmpty() && b.isEmpty()) continue;
      Timetable.times(a, b);
      bells.add(new Timetable.Bell(entry.getKey(), a, b));
    }
    return bells;
  }

  private void preview() {
    String first = value(monday);
    if (first.isEmpty()) throw new IllegalArgumentException("请先填写第一教学周的周一。PDF 的打印日期不能代替开学日期。");
    List<Timetable.Bell> bells = readBells();
    Set<Integer> chosen = new LinkedHashSet<>(selected);
    boolean history = past.isChecked(), alarm = reminders.isChecked();
    work(
        "正在按周次展开并检查重复",
        () -> Timetable.expand(proposal, chosen, first, bells, repo.load(), history, Time.now()),
        p -> {
          StringBuilder msg =
              new StringBuilder(
                  "展开 "
                      + p.total
                      + " 次课，可导入 "
                      + p.events.size()
                      + " 次。\n跳过已结束 "
                      + p.past
                      + " 次，已存在 "
                      + p.duplicates
                      + " 次。\n");
          if (p.conflicts > 0)
            msg.append("\n有 ").append(p.conflicts).append(" 次与已有安排冲突。课程和原安排都会保留，导入后请让秘书协助调整。\n");
          for (Event e : p.events)
            msg.append("\n")
                .append(Time.format(e.start))
                .append("–")
                .append(Time.clock(e.end))
                .append(" ")
                .append(e.title)
                .append(" ")
                .append(e.location);
          if (p.events.isEmpty()) {
            new AlertDialog.Builder(this)
                .setTitle("没有新增课次")
                .setMessage(msg)
                .setPositiveButton("返回核对", null)
                .show();
            return;
          }
          new AlertDialog.Builder(this)
              .setTitle("确认导入课程")
              .setMessage(msg)
              .setNegativeButton("继续核对", null)
              .setPositiveButton(
                  "确认导入",
                  (d, w) ->
                      work(
                          "正在保存课程和提醒",
                          () -> {
                            State saved = repo.commitTimetable(p, alarm);
                            try {
                              Reminders.reconcile(this, false);
                            } catch (Exception ignored) {
                              /* Calendar is already saved; permission status remains visible. */
                            }
                            return saved;
                          },
                          s -> {
                            Toast.makeText(
                                    this, "已导入 " + p.events.size() + " 次课程", Toast.LENGTH_LONG)
                                .show();
                            String date = Time.format(p.events.get(0).start).substring(0, 10);
                            startActivity(
                                new Intent(this, MainActivity.class)
                                    .setFlags(
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                                            | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    .putExtra("showCalendar", true)
                                    .putExtra("calendarDate", date)
                                    .putExtra("askNotifications", alarm));
                            finish();
                          }))
              .show();
        });
  }
}
