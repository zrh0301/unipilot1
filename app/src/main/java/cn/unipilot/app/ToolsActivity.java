package cn.unipilot.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import cn.unipilot.app.databinding.ActivityToolsBinding;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Model.Window;
import com.google.gson.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public class ToolsActivity extends Activity {
  private ActivityToolsBinding binding;
  private Repository repo;
  private cn.unipilot.app.Settings settings;
  private State state = new State();
  private int page = 0;
  private String focusReminder;
  private AssistantPanel assistant;
  private int lastPage = -1;

  State snapshot() {
    return state;
  }

  void showAssistant() {
    page = 3;
    render();
  }

  void studySaved() {
    page = 0;
    focusReminder = null;
    refresh();
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED)
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 101);
    else if (!Reminders.notificationsAllowed(this)) toast("日程已保存，请到设置开启通知");
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] granted) {
    super.onRequestPermissionsResult(request, permissions, granted);
    refresh();
  }

  @Override
  protected void onActivityResult(int request, int code, Intent result) {
    super.onActivityResult(request, code, result);
    if (assistant != null) assistant.result(request, code, result);
  }

  @Override
  public Object onRetainNonConfigurationInstance() {
    return assistant == null ? null : assistant.retained();
  }

  private boolean alive = true;
  private final int ink = Color.rgb(23, 60, 54), muted = Color.rgb(99, 113, 107);

  @Override
  public void onCreate(Bundle bundle) {
    super.onCreate(bundle);
    binding = ActivityToolsBinding.inflate(getLayoutInflater());
    setContentView(binding.getRoot());
    ((View) binding.todayTab.getParent()).setVisibility(View.GONE);
    Button back = new Button(this);
    back.setText("‹ 返回");
    back.setAllCaps(false);
    binding.getRoot().addView(back, 0, new LinearLayout.LayoutParams(-1, -2));
    back.setOnClickListener(v -> finish());
    repo = Repository.get(this);
    settings = new cn.unipilot.app.Settings(this);
    assistant =
        new AssistantPanel(
            this, repo, settings, (AssistantPanel.Conversation) getLastNonConfigurationInstance());
    binding.assistantTab.setOnClickListener(v -> showAssistant());
    page = getIntent().getIntExtra("page", 0);
    if (bundle != null) page = bundle.getInt("page", 0);
    binding
        .getRoot()
        .setOnApplyWindowInsetsListener(
            (v, insets) -> {
              int top, bottom;
              if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars());
                top = i.top;
                bottom = i.bottom;
              } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
              }
              v.setPadding(dp(20), top + dp(12), dp(20), bottom + dp(12));
              return insets;
            });
    binding.todayTab.setOnClickListener(
        v -> {
          page = 0;
          focusReminder = null;
          refresh();
        });
    binding.inboxTab.setOnClickListener(
        v -> {
          page = 1;
          refresh();
        });
    binding.settingsTab.setOnClickListener(
        v -> {
          page = 2;
          refresh();
        });
    handleIntent(getIntent());
    if (bundle == null && getIntent().getBooleanExtra("configureModel", false)) configureModel();
  }

  @Override
  protected void onResume() {
    super.onResume();
    refresh();
    if (page == 1) QqSyncService.foreground(this, this::refresh);
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putInt("page", page);
  }

  @Override
  protected void onDestroy() {
    alive = false;
    super.onDestroy();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    handleIntent(intent);
  }

  private void handleIntent(Intent intent) {
    if (Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
      String text = intent.getStringExtra(Intent.EXTRA_TEXT);
      intent.setAction(null);
      if (text != null && !text.trim().isEmpty())
        new AlertDialog.Builder(this)
            .setTitle("接收分享文字")
            .setMessage(text.length() > 12000 ? "内容过长，请选取必要片段。" : text)
            .setNegativeButton("取消", null)
            .setPositiveButton("存入本机收件箱", (d, w) -> saveInbox(text, "系统分享"))
            .show();
    }
    // Opening a notification only navigates. A tap is not evidence of user confirmation.
    if (Reminders.OPEN.equals(intent.getAction())) {
      focusReminder = intent.getStringExtra("reminderKey");
      page = 0;
      intent.setAction(null);
      refresh();
    }
  }

  int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  <T> void work(Callable<T> action, Consumer<T> done) {
    binding.status.setText("正在处理…");
    UniPilotApp.WORK.execute(
        () -> {
          try {
            T value = action.call();
            runOnUiThread(
                () -> {
                  if (alive) {
                    binding.status.setText("私人安排留在本机 · 北京时间");
                    try {
                      done.accept(value);
                    } catch (Exception callbackError) {
                      error(callbackError);
                    }
                  }
                });
          } catch (Exception e) {
            runOnUiThread(
                () -> {
                  if (alive) {
                    binding.status.setText("操作未完成，请查看当前状态");
                    error(e);
                  }
                });
          }
        });
  }

  void error(Exception e) {
    String message = e.getMessage();
    if (e instanceof java.time.DateTimeException) message = "请核对日期时间，例如 2027-01-06 18:00";
    if (e instanceof NumberFormatException) message = "请用整数填写分钟数";
    if (message == null || message.length() > 250) message = "处理失败，请检查配置、权限和网络。私有内容未写入日志。";
    new AlertDialog.Builder(this)
        .setTitle("需要核对")
        .setMessage(message)
        .setPositiveButton("知道了", null)
        .show();
  }

  void refresh() {
    work(
        () -> {
          Reminders.reconcile(this, false);
          return repo.load();
        },
        s -> {
          if (s.revision >= state.revision) {
            state = s;
            render();
          }
        });
  }

  TextView text(LinearLayout box, String value, int size, boolean bold) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(bold ? ink : muted);
    if (bold) t.setTypeface(null, Typeface.BOLD);
    t.setPadding(0, dp(3), 0, dp(7));
    box.addView(t);
    return t;
  }

  void button(LinearLayout box, String label, Runnable action) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    box.addView(b, new LinearLayout.LayoutParams(-1, -2));
    b.setOnClickListener(v -> action.run());
  }

  LinearLayout column() {
    LinearLayout b = new LinearLayout(this);
    b.setOrientation(LinearLayout.VERTICAL);
    b.setPadding(dp(4), dp(4), dp(4), dp(8));
    return b;
  }

  LinearLayout card() {
    LinearLayout c = column();
    c.setPadding(dp(16), dp(14), dp(16), dp(12));
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.WHITE);
    bg.setCornerRadius(dp(8));
    c.setBackground(bg);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.bottomMargin = dp(12);
    binding.content.addView(c, p);
    return c;
  }

  EditText field(LinearLayout parent, String label, String value, int type) {
    text(parent, label, 13, false);
    EditText e = new EditText(this);
    e.setText(value);
    e.setTextSize(16);
    e.setInputType(type);
    e.setSingleLine((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
    parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
    return e;
  }

  EditText field(LinearLayout parent, String label, String value) {
    return field(parent, label, value, InputType.TYPE_CLASS_TEXT);
  }

  String value(EditText e) {
    return e.getText().toString().trim();
  }

  int integer(EditText e) {
    return Integer.parseInt(value(e));
  }

  void form(String title, LinearLayout content, String ok, Consumer<AlertDialog> handler) {
    ScrollView scroll = new ScrollView(this);
    scroll.setPadding(dp(18), dp(8), dp(18), 0);
    scroll.addView(content);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton(ok, null)
            .create();
    dialog.setOnShowListener(
        v ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    w -> {
                      try {
                        handler.accept(dialog);
                      } catch (Exception ex) {
                        error(ex);
                      }
                    }));
    dialog.show();
  }

  private void render() {
    if (assistant != null) assistant.rememberInput();
    if (lastPage != page) binding.pageScroll.scrollTo(0, 0);
    lastPage = page;
    binding.content.removeAllViews();
    binding.assistantTab.setAlpha(page == 3 ? 1f : .55f);
    binding.todayTab.setAlpha(page == 0 ? 1f : .55f);
    binding.inboxTab.setAlpha(page == 1 ? 1f : .55f);
    binding.settingsTab.setAlpha(page == 2 ? 1f : .55f);
    if (page == 0) today();
    else if (page == 1) inbox();
    else if (page == 3) assistant.draw();
    else settingsPage();
  }

  private void eventCard(Event e) {
    LinearLayout c = card();
    text(c, e.title + (e.cancelled ? " · 已取消" : e.done ? " · 已完成" : ""), 18, true);
    text(
        c,
        Time.format(e.start)
            + " 至 "
            + (Time.format(e.start).substring(0, 10).equals(Time.format(e.end).substring(0, 10))
                ? Time.clock(e.end)
                : Time.format(e.end))
            + "\n"
            + e.location,
        15,
        false);
    if (e.origin != null) assistant.context(c, e);
    if (e.active()) {
      if (e.origin == null || e.travelMinutes > 0)
        text(
            c,
            "最晚出发 "
                + Time.format(e.departure())
                + " · 步行估计 "
                + e.travelMinutes
                + " 分钟 · 提前 "
                + e.bufferMinutes
                + " 分钟",
            14,
            false);
      for (Alarm a : state.alarms)
        if (a.eventId.equals(e.id) && a.version == e.version) {
          text(c, a.status, 13, false);
          if (a.submittedMinute > 0)
            text(
                c,
                "提交通知 "
                    + Time.format(a.submittedMinute)
                    + (a.confirmedMinute > 0 ? "\n本人确认 " + Time.format(a.confirmedMinute) : ""),
                13,
                false);
          if (Reminders.mayConfirm(a))
            button(
                c,
                "我已看到这条提醒",
                () ->
                    work(
                        () -> Reminders.confirmSeen(this, a.eventId, a.version),
                        ok -> {
                          if (!ok) toast("提醒状态已变化，请查看最新安排");
                          refresh();
                        }));
        }
      for (Fixed f : state.fixed)
        if (e.occupied().overlaps(f.window)) text(c, "仍与「" + f.title + "」冲突", 14, true);
      for (Task t : state.tasks)
        if (!t.completed)
          for (Window w : t.blocks)
            if (w.overlaps(e.occupied())) {
              text(c, "仍挤占「" + t.title + "」，可反馈工时后重排", 14, true);
              break;
            }
    }
    if (!e.evidence.trim().isEmpty()) text(c, "依据\n" + e.evidence, 13, false);
    if (e.active() && e.end > Time.now() && e.origin == null)
      button(c, "核对 / 更正该活动", () -> editEvent(null, e.id));
  }

  private void today() {
    text(binding.content, Time.today() + " · 今日与近期安排", 20, true);
    List<Event> events = new ArrayList<>(state.events);
    long now = Time.now();
    events.sort(
        Comparator.comparingInt((Event e) -> !e.active() || e.end <= now ? 1 : 0)
            .thenComparingLong(Event::departure));
    Event first = null;
    for (Event e : events) {
      if (e.active() && (e.id + "/" + e.version).equals(focusReminder)) {
        first = e;
        break;
      }
      if (first == null && e.active() && e.end > now) first = e;
    }
    int pending = 0;
    for (Inbox i : state.inbox) if ("待处理".equals(i.state)) pending++;
    if (pending > 0)
      button(binding.content, "收件箱有 " + pending + " 条待核对", () -> binding.inboxTab.performClick());
    if (first != null) eventCard(first);
    if (first == null) {
      LinearLayout welcome = card();
      text(welcome, "今天想安排什么？", 19, true);
      text(welcome, "说出要做的事，助手会接着问时间和时长。", 14, false);
      button(welcome, "语音或文字安排", this::showAssistant);
    }
    LinearLayout actions = column();
    binding.content.addView(actions);
    text(actions, "添加安排", 16, true);
    button(actions, "新增固定活动", () -> editEvent(null, null));
    button(actions, "新增截止任务", this::addTask);
    button(actions, "录入课程 / 锁定时段", () -> addWindow(true));
    button(actions, "录入可补排时段", () -> addWindow(false));
    if (repo.canUndo(state.revision))
      button(
          actions,
          "撤销上次更正",
          () ->
              new AlertDialog.Builder(this)
                  .setTitle("撤销上次更正")
                  .setMessage("恢复更正前的工作块和活动，提醒会使用新版本。若时间已过，需要手动处理。")
                  .setNegativeButton("保留", null)
                  .setPositiveButton(
                      "撤销",
                      (d, w) ->
                          work(
                              () -> {
                                repo.undo();
                                Reminders.reconcile(this, false);
                                return true;
                              },
                              v -> refresh()))
                  .show());
    for (Event e : events) if (e != first) eventCard(e);
    for (Task t : state.tasks) {
      LinearLayout c = card();
      text(c, t.title + (t.completed ? " · 已完成" : ""), 18, true);
      text(
          c,
          "截止 " + Time.format(t.deadline) + "\n最近一次反馈剩余 " + t.remainingMinutes + " 分钟",
          14,
          false);
      for (Window w : t.blocks) text(c, w.toString(), 14, false);
      if (!t.completed) {
        String issue = ChangeSummary.outstanding(t, state, Time.now());
        if (!issue.isEmpty()) text(c, issue, 14, true);
      }
      if (!t.completed) {
        button(c, "反馈剩余工时 / 补排", () -> progress(t));
        button(c, "标记完成", () -> complete(t));
      }
    }
    if (!state.fixed.isEmpty()) {
      LinearLayout c = card();
      text(c, "锁定事项", 18, true);
      for (Fixed f : state.fixed) assistant.course(c, f);
    }
    if (!state.availability.isEmpty()) {
      LinearLayout c = card();
      text(c, "本人允许补排的时间", 18, true);
      for (Window w : state.availability) text(c, w.toString(), 14, false);
    }
    if (!state.audit.isEmpty()) {
      LinearLayout c = card();
      text(c, "最近的执行记录", 17, true);
      for (int i = state.audit.size() - 1; i >= Math.max(0, state.audit.size() - 5); i--) {
        Audit a = state.audit.get(i);
        text(c, Time.format(a.at) + "\n" + a.message, 13, false);
      }
    }
  }

  private void inbox() {
    text(binding.content, "QQ 收件", 20, true);
    LinearLayout sync = card();
    automationButton(sync);
    if (!QqSyncService.enabled(this))
      button(
          sync,
          "配置与绑定 QQ 机器人",
          () -> {
            page = 2;
            render();
          });
    String last = QqSyncService.status(this);
    if (!last.isEmpty()) text(sync, last, 13, false);
    button(
        sync,
        "领取 QQ 私聊",
        () ->
            work(
                () -> QqSyncService.receive(this, true),
                d -> {
                  toast("新收 " + d.added + " 条，已安排 " + d.planned + " 条");
                  refresh();
                }));
    text(sync, "仅处理你发给已绑定机器人的私聊文字。聊天记录需 QQ 返回完整正文。图片、语音或空卡片请改发文字。", 13, false);
    LinearLayout input = card();
    EditText source =
        field(
            input,
            "粘贴文字（先保存在本机）",
            "",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    source.setMinLines(4);
    source.setMaxLines(9);
    button(input, "存入收件箱", () -> saveInbox(value(source), "本地粘贴"));
    for (int index = state.inbox.size() - 1; index >= 0; index--) {
      Inbox item = state.inbox.get(index);
      LinearLayout c = card();
      text(c, item.state + " · " + item.source, 16, true);
      if (!item.note.isEmpty()) text(c, item.note, 15, true);
      TextView body = text(c, item.text, 15, false);
      if (item.text.length() > 170) {
        body.setMaxLines(4);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button(
            c, "展开或收起原文", () -> body.setMaxLines(body.getMaxLines() == 4 ? Integer.MAX_VALUE : 4));
      }
      text(
          c,
          (item.id.startsWith("qq:") ? "QQ 收件 " : "本机收件 ") + Time.format(item.receivedMinute),
          12,
          false);
      if (QqPlan.canUndo(state, item)) button(c, "撤销这条安排", () -> undoQq(item));
      if ("待处理".equals(item.state) && item.id.startsWith("qq:")) {
        if (item.note.isEmpty() || item.suggested) button(c, "查看排期建议", () -> reviewQq(item));
        button(
            c,
            "无需安排",
            () ->
                work(
                    () ->
                        repo.mutate(
                            state.revision,
                            s -> {
                              for (Inbox i : s.inbox)
                                if (i.id.equals(item.id) && "待处理".equals(i.state)) {
                                  i.state = "已忽略";
                                  i.note = "";
                                }
                            }),
                    ignored -> refresh()));
      }
      if ("待处理".equals(item.state)) {
        button(c, "核对事项与影响", () -> editEvent(item, null));
        button(c, "交给助手拆解或排期", () -> assistant.inbox(item));
      }
      button(
          c,
          "删除这条收件文字",
          () ->
              new AlertDialog.Builder(this)
                  .setTitle("删除收件箱副本？")
                  .setMessage(
                      item.scheduled.isEmpty() ? "已确认事项中的原文依据会保留。" : "已安排的日程保留，删除收件后将无法从这里撤销。")
                  .setNegativeButton("保留", null)
                  .setPositiveButton(
                      "删除",
                      (d, w) -> {
                        long expected = state.revision;
                        work(
                            () ->
                                repo.mutate(
                                    expected, s -> s.inbox.removeIf(i -> i.id.equals(item.id))),
                            s -> refresh());
                      })
                  .show());
    }
  }

  private void automationButton(LinearLayout box) {
    boolean enabled = QqSyncService.enabled(this);
    text(box, enabled ? "自动收取与安排已开启" : "目前手动收取", 16, true);
    if (enabled) {
      button(
          box,
          "关闭自动收取与安排",
          () -> {
            QqSyncService.disable(this);
            render();
          });
    } else button(box, "开启自动收取与安排", this::enableQq);
  }

  private void enableQq() {
    new AlertDialog.Builder(this)
        .setTitle("让秘书处理 QQ 转发？")
        .setMessage(
            "自动领取已绑定机器人的未读文字。明确且无冲突的新活动和作业会直接加入日程并设置提醒。未写用时的作业预留 60 分钟，报告、论文和设计预留 120 分钟。\n\n"
                + "相对日期、变更和冲突等你核对。后台只在手机上解析，不调用模型。可在 QQ 收件撤销未改动的安排。\n\n"
                + "后台约每 15 分钟检查，系统可能延迟。打开应用也会检查。")
        .setNegativeButton("保持手动", null)
        .setPositiveButton(
            "开启",
            (dialog, which) ->
                work(
                    () -> {
                      QqSyncService.enable(this);
                      return true;
                    },
                    ok -> {
                      render();
                      QqSyncService.foreground(this, this::refresh);
                      if (Build.VERSION.SDK_INT >= 33
                          && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                              != android.content.pm.PackageManager.PERMISSION_GRANTED)
                        requestPermissions(
                            new String[] {Manifest.permission.POST_NOTIFICATIONS}, 101);
                    }))
        .show();
  }

  private void reviewQq(Inbox item) {
    State before = state;
    work(
        () -> QqPlan.preview(before, item, settings.secretaryProfile(), Time.now()),
        plan -> {
          AlertDialog.Builder dialog =
              new AlertDialog.Builder(this)
                  .setTitle("核对安排")
                  .setMessage(plan.reason + "\n" + plan.summary)
                  .setNegativeButton("返回", null);
          if (plan.relative) {
            java.time.LocalDate ref =
                java.time.LocalDate.parse(Time.format(item.receivedMinute).substring(0, 10));
            dialog.setNeutralButton(
                "选原消息日期",
                (d, w) -> {
                  DatePickerDialog picker =
                      new DatePickerDialog(
                          this,
                          (view, y, m, day) -> {
                            Inbox relative = item.copy();
                            relative.receivedMinute =
                                Time.at(java.time.LocalDate.of(y, m + 1, day), 0, 0);
                            reviewQq(relative);
                          },
                          ref.getYear(),
                          ref.getMonthValue() - 1,
                          ref.getDayOfMonth());
                  picker.getDatePicker().setMaxDate(System.currentTimeMillis());
                  picker.show();
                });
          }
          if (plan.ready())
            dialog.setPositiveButton(
                "确认安排",
                (d, w) ->
                    work(
                        () -> {
                          synchronized (repo) {
                            State current = repo.load();
                            repo.save(
                                plan.apply(current, Time.now(), true), current.revision, false);
                          }
                          Reminders.reconcile(this, false);
                          return true;
                        },
                        ok -> {
                          toast("已加入日程");
                          refresh();
                        }));
          dialog.show();
        });
  }

  private void undoQq(Inbox item) {
    long expected = state.revision;
    new AlertDialog.Builder(this)
        .setTitle("撤销这条收件生成的安排？")
        .setMessage(item.note + "\n\n同时取消对应提醒，其他日程保留。")
        .setNegativeButton("保留", null)
        .setPositiveButton(
            "撤销安排",
            (d, w) ->
                work(
                    () -> {
                      repo.mutate(expected, s -> QqPlan.undo(s, item.id, Time.now()));
                      Reminders.reconcile(this, false);
                      return true;
                    },
                    ok -> {
                      toast("已撤销");
                      refresh();
                    }))
        .show();
  }

  private void saveInbox(String source, String origin) {
    if (source.trim().isEmpty() || source.length() > 12000) {
      error(new IllegalArgumentException("请提供 1 至 12000 字必要文字"));
      return;
    }
    work(
        () -> {
          State s = repo.load();
          s.inbox.add(new Inbox(UUID.randomUUID().toString(), source, origin, Time.now()));
          return repo.save(s, s.revision, false);
        },
        s -> {
          page = 1;
          refresh();
        });
  }

  private void editEvent(Inbox item, String selectedId) {
    NoticeParser.Draft draft =
        item == null ? new NoticeParser.Draft() : new NoticeParser().parse(item.text, state.events);
    List<Event> choices = new ArrayList<>();
    for (Event e : state.events)
      if (e.active() && e.end > Time.now() && e.origin == null) choices.add(e);
    LinearLayout box = column();
    if (item != null) text(box, "原文 · " + item.source + "\n" + item.text, 14, false);
    Spinner selector = new Spinner(this);
    List<String> names = new ArrayList<>(java.util.Arrays.asList("请选择原事项或新建", "新建独立活动"));
    for (Event e : choices) names.add(e.title + " · " + Time.format(e.start) + " · " + e.location);
    selector.setAdapter(
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
    box.addView(selector);
    TextView original = text(box, "", 14, false);
    EditText title = field(box, "事项名称", "");
    EditText start = field(box, "开始 · yyyy-MM-dd HH:mm（北京时间）", "");
    EditText end = field(box, "结束 · yyyy-MM-dd HH:mm", "");
    EditText location = field(box, "地点", "");
    EditText travel = field(box, "预计路程（分钟）", "", InputType.TYPE_CLASS_NUMBER);
    EditText buffer = field(box, "提前到场（分钟）", "0", InputType.TYPE_CLASS_NUMBER);
    CheckBox cancel = new CheckBox(this);
    cancel.setText("本次活动取消");
    box.addView(cancel);
    TextView questions = text(box, String.join("\n", draft.questions), 14, false);
    CheckBox checked = new CheckBox(this);
    checked.setText("已核对原事项、绝对日期、适用角色和路程");
    box.addView(checked);
    EditText[] inputs = {title, start, end, location, travel, buffer};
    int[] editVersion = {0};
    android.text.TextWatcher changes =
        new android.text.TextWatcher() {
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          public void onTextChanged(CharSequence s, int start, int before, int count) {}

          public void afterTextChanged(android.text.Editable s) {
            editVersion[0]++;
            checked.setChecked(false);
          }
        };
    for (EditText field : inputs) field.addTextChangedListener(changes);
    location.addTextChangedListener(
        new android.text.TextWatcher() {
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          public void onTextChanged(CharSequence s, int start, int before, int count) {}

          public void afterTextChanged(android.text.Editable s) {
            travel.setText("");
          }
        });
    cancel.setOnCheckedChangeListener(
        (view, yes) -> {
          editVersion[0]++;
          checked.setChecked(false);
          for (EditText field : inputs) field.setEnabled(!yes);
        });
    int[] selected = {-1};
    java.util.function.IntConsumer select =
        pos -> {
          if (selected[0] == pos) return;
          selected[0] = pos;
          Event old = pos >= 2 ? choices.get(pos - 2) : null;
          original.setText(
              old == null
                  ? ""
                  : "原安排\n"
                      + old.title
                      + " · "
                      + old.location
                      + "\n"
                      + Time.format(old.start)
                      + " 至 "
                      + Time.format(old.end)
                      + "\n原出发时间 "
                      + Time.format(old.departure()));
          original.setVisibility(old == null ? View.GONE : View.VISIBLE);
          // Fill from the selected occurrence only, never from another form's previous values.
          title.setText(old == null ? "" : old.title);
          start.setText(
              !draft.start.isEmpty()
                  ? draft.start
                  : draft.canReuseTime(old) ? Time.format(old.start) : "");
          end.setText(
              !draft.end.isEmpty()
                  ? draft.end
                  : draft.canReuseTime(old) ? Time.format(old.end) : "");
          location.setText(
              !draft.location.isEmpty() ? draft.location : old == null ? "" : old.location);
          boolean samePlace = old != null && old.location.equals(value(location));
          travel.setText(samePlace ? String.valueOf(old.travelMinutes) : "");
          travel.setHint(samePlace ? "分钟" : "请核对路程，无需出行填 0");
          buffer.setText(
              String.valueOf(
                  draft.buffer != null ? draft.buffer : old == null ? 0 : old.bufferMinutes));
          cancel.setChecked(false);
          cancel.setVisibility(old == null ? View.GONE : View.VISIBLE);
          checked.setChecked(false);
          editVersion[0]++;
        };
    int initial = (item != null && (draft.change || !draft.matchingIds.isEmpty())) ? 0 : 1;
    String target = selectedId != null ? selectedId : draft.suggestedTarget(choices);
    if (target != null)
      for (int i = 0; i < choices.size(); i++)
        if (choices.get(i).id.equals(target)) initial = i + 2;
    selector.setSelection(initial);
    select.accept(initial);
    selector.setOnItemSelectedListener(
        new AdapterView.OnItemSelectedListener() {
          public void onNothingSelected(AdapterView<?> parent) {}

          public void onItemSelected(AdapterView<?> parent, View v, int pos, long id) {
            select.accept(pos);
          }
        });
    if (item != null)
      button(
          box,
          "云端辅助提取",
          () -> {
            int requested = editVersion[0];
            if (cancel.isChecked()) {
              toast("取消活动只核对原场次");
              return;
            }
            approveCloud(
                item.text,
                model -> {
                  if (!box.isAttachedToWindow() || requested != editVersion[0]) {
                    toast("表单已变化，未应用先前的模型结果");
                    return;
                  }
                  if (!model.start.isEmpty()) start.setText(model.start);
                  if (!model.end.isEmpty()) end.setText(model.end);
                  if (!model.location.isEmpty() && !model.location.equals(value(location)))
                    location.setText(model.location);
                  if (model.buffer != null) buffer.setText(String.valueOf(model.buffer));
                  List<String> warnings = new ArrayList<>(draft.questions);
                  warnings.addAll(model.questions);
                  questions.setText(String.join("\n", warnings));
                  checked.setChecked(false);
                });
          });
    long expected = state.revision;
    String newId = UUID.randomUUID().toString();
    form(
        "核对活动",
        box,
        "查看影响",
        dialog -> {
          int pos = selector.getSelectedItemPosition();
          if (pos == 0) throw new IllegalArgumentException("请先选择原事项或明确新建");
          if (!checked.isChecked()) throw new IllegalArgumentException("请先核对原文与必填信息");
          Event existing = pos >= 2 ? choices.get(pos - 2) : null;
          Event proposed;
          if (cancel.isChecked()) {
            if (existing == null) throw new IllegalArgumentException("请选择要取消的原场次");
            proposed = existing.copy();
          } else {
            if (value(start).isEmpty() || value(end).isEmpty())
              throw new IllegalArgumentException("请填写完整的开始和结束时间");
            if (value(travel).isEmpty()) throw new IllegalArgumentException("请填写本次路程，无需出行填 0");
            proposed =
                new Event(
                    existing == null ? newId : existing.id,
                    value(title),
                    value(location),
                    Time.parse(value(start)),
                    Time.parse(value(end)),
                    integer(travel),
                    integer(buffer));
          }
          proposed.version = existing == null ? 1 : existing.version;
          proposed.cancelled = cancel.isChecked();
          proposed.evidence =
              item == null ? (existing == null ? "本人手动录入" : existing.evidence) : item.text;
          Planner.Change command =
              new Planner.Change(proposed, expected, item == null ? null : item.id);
          int version = editVersion[0];
          work(
              () -> Planner.preview(repo.load(), command, Time.now()),
              p -> {
                if (dialog.isShowing() && version == editVersion[0]) showPreview(p, dialog);
                else toast("核对内容已变化，请重新查看影响");
              });
        });
  }

  private void showPreview(Planner.Preview p, AlertDialog editor) {
    boolean offer = p.replanAllowed && !p.tasks.isEmpty();
    AlertDialog.Builder builder =
        new AlertDialog.Builder(this)
            .setTitle(p.after.cancelled ? "确认取消这一场？" : p.before == null ? "确认新增活动" : "确认这次变化")
            .setMessage(ChangeSummary.describe(p))
            .setNegativeButton("再核对", null)
            .setPositiveButton(
                offer
                    ? "更新并补排"
                    : p.after.cancelled
                        ? "确认取消"
                        : p.before == null ? "确认新增" : p.tasks.isEmpty() ? "确认更新" : "只更新活动",
                null);
    if (offer) builder.setNeutralButton("只更新活动", null);
    AlertDialog review = builder.create();
    review.setOnShowListener(
        v -> {
          review
              .getButton(AlertDialog.BUTTON_POSITIVE)
              .setOnClickListener(w -> commit(p, offer, editor, review));
          if (offer)
            review
                .getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(w -> commit(p, false, editor, review));
        });
    review.show();
  }

  private void commit(Planner.Preview p, boolean replan, AlertDialog editor, AlertDialog review) {
    review.getButton(-1).setEnabled(false);
    if (review.getButton(AlertDialog.BUTTON_NEUTRAL) != null)
      review.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
    work(
        () -> {
          repo.commit(p, replan);
          Reminders.reconcile(this, false);
          return true;
        },
        v -> {
          review.dismiss();
          editor.dismiss();
          page = 0;
          refresh();
        });
    // A failed commit requires closing the review and regenerating it, which also revalidates time.
  }

  private void addWindow(boolean locked) {
    LinearLayout box = column();
    EditText title = locked ? field(box, "锁定事项名称", "课程") : null;
    EditText start = field(box, "开始 · yyyy-MM-dd HH:mm", ""),
        end = field(box, "结束 · yyyy-MM-dd HH:mm", "");
    text(box, "仅登记本次时段，未登记时间仍视为未知。", 14, false);
    form(
        locked ? "锁定课程或活动" : "允许补排的时段",
        box,
        "保存",
        d -> {
          Window window = new Window(Time.parse(value(start)), Time.parse(value(end)));
          if (window.end <= Time.now()) throw new IllegalArgumentException("请填写未来时段");
          String name = locked ? value(title) : "";
          if (locked && name.trim().isEmpty()) throw new IllegalArgumentException("请填写名称");
          long expected = state.revision;
          work(
              () ->
                  repo.mutate(
                      expected,
                      s -> {
                        if (locked) s.fixed.add(new Fixed(name, window));
                        else s.availability.add(window);
                        s.log("录入" + (locked ? "锁定" : "可用") + "时段", Time.now());
                      }),
              s -> {
                d.dismiss();
                refresh();
              });
        });
  }

  private void addTask() {
    LinearLayout box = column();
    EditText name = field(box, "任务名称", "");
    EditText deadline = field(box, "截止 · yyyy-MM-dd HH:mm", "");
    EditText minutes = field(box, "剩余总工时（分钟）", "60", InputType.TYPE_CLASS_NUMBER);
    EditText start = field(box, "已有工作块开始（可不填）", ""), end = field(box, "已有工作块结束（可不填）", "");
    text(box, "留空时只登记任务。之后可录入可用时段并反馈工时，查看补排。", 14, false);
    form(
        "新增截止任务",
        box,
        "保存",
        d -> {
          String title = value(name);
          int remaining = integer(minutes);
          long due = Time.parse(value(deadline));
          if (title.trim().isEmpty() || remaining <= 0 || remaining > 10080 || due <= Time.now())
            throw new IllegalArgumentException("请核对名称、工时和未来截止时间");
          Task t = new Task(UUID.randomUUID().toString(), title, due, remaining);
          if (!value(start).isEmpty() || !value(end).isEmpty()) {
            Window block = new Window(Time.parse(value(start)), Time.parse(value(end)));
            if (block.end > due || block.start < Time.now() || block.minutes() > remaining)
              throw new IllegalArgumentException("工作块须在当前时刻和截止之间，且不超过剩余工时");
            if (Intervals.minutes(ScheduleRules.free(state, Collections.singletonList(block), null))
                != block.minutes())
              throw new IllegalArgumentException("工作块占用了用餐、任务切换、课程通勤或已有安排，请调整时间");
            t.blocks.add(block);
          }
          long expected = state.revision;
          work(
              () ->
                  repo.mutate(
                      expected,
                      s -> {
                        s.tasks.add(t);
                        s.log("创建任务「" + title + "」", Time.now());
                      }),
              s -> {
                d.dismiss();
                refresh();
              });
        });
  }

  private void progress(Task task) {
    LinearLayout box = column();
    EditText remaining =
        field(
            box,
            "还需多少分钟？已有的未来时段会先保留。",
            String.valueOf(task.remainingMinutes),
            InputType.TYPE_CLASS_NUMBER);
    form(
        "反馈 " + task.title,
        box,
        "查看补排",
        d -> {
          int amount = integer(remaining);
          long expected = state.revision;
          work(
              () -> Planner.progress(repo.load(), task.id, amount, Time.now()),
              p -> {
                StringBuilder message = new StringBuilder("未完成部分的安排\n");
                for (Window w : p.blocks) message.append(w).append("\n");
                if (p.missingMinutes > 0)
                  message.append("截止前还差 ").append(p.missingMinutes).append(" 分钟");
                if (amount == 0) message.append("将标记完成，并移除后续工作块。");
                new AlertDialog.Builder(this)
                    .setTitle("确认剩余工时 " + amount + " 分钟")
                    .setMessage(message)
                    .setNegativeButton("再核对", null)
                    .setPositiveButton(
                        "确认",
                        (a, b) ->
                            work(
                                () ->
                                    repo.mutate(
                                        expected,
                                        s -> {
                                          Planner.TaskPlan current =
                                              Planner.progress(s, task.id, amount, Time.now());
                                          if (!current.blocks.equals(p.blocks)
                                              || current.missingMinutes != p.missingMinutes)
                                            throw new IllegalStateException("时间已变化，请重新查看");
                                          Task t = s.task(task.id);
                                          t.remainingMinutes = amount;
                                          t.blocks = current.blocks;
                                          t.completed = amount == 0;
                                          s.log(
                                              "反馈「" + t.title + "」剩余 " + amount + " 分钟",
                                              Time.now());
                                        }),
                                s -> {
                                  d.dismiss();
                                  refresh();
                                }))
                    .show();
              });
        });
  }

  private void complete(Task task) {
    new AlertDialog.Builder(this)
        .setTitle("确认已完成？")
        .setMessage(task.title + " 的后续工作块将移除。")
        .setNegativeButton("继续", null)
        .setPositiveButton(
            "已完成",
            (d, w) ->
                work(
                    () ->
                        repo.mutate(
                            state.revision,
                            s -> {
                              Task t = s.task(task.id);
                              t.completed = true;
                              t.remainingMinutes = 0;
                              t.blocks.clear();
                              s.log("完成「" + t.title + "」", Time.now());
                            }),
                    s -> refresh()))
        .show();
  }

  private void approveCloud(String source, Consumer<NoticeParser.Draft> done) {
    work(
        () -> settings.model(),
        config -> {
          if (config.endpoint.isEmpty() || config.key.isEmpty() || config.model.isEmpty())
            throw new IllegalArgumentException("请先在设置中配置模型服务。也可直接手动核对。");
          Network.validate(config.endpoint, false);
          LinearLayout box = column();
          text(box, "只发送下方文字。请删除无关姓名、学号和联系方式。完整日程与空闲集合不会加入请求。拒绝仍可手动填写。", 14, false);
          text(box, "接收方 " + config.endpoint + "\n模型 " + config.model, 14, true);
          EditText snippet =
              field(
                  box,
                  "即将外发的片段",
                  PrivacyFilter.mask(source),
                  InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
          snippet.setMinLines(5);
          form(
              "逐次授权云模型",
              box,
              "同意发送此片段",
              dialog -> {
                String approved = value(snippet);
                work(
                    () -> CloudExtractor.extract(config, approved),
                    draft -> {
                      dialog.dismiss();
                      done.accept(draft);
                    });
              });
        });
  }

  private void settingsPage() {
    LinearLayout c = card();
    text(c, "权限与本地数据", 18, true);
    text(
        c,
        "通知 "
            + (Reminders.notificationsAllowed(this) ? "已允许" : "未允许或渠道关闭")
            + "\n提醒提交后仍需真机验证。系统强制停止可能导致提醒无法到达。",
        14,
        false);
    button(
        c,
        "申请通知权限",
        () -> {
          if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 100);
          else
            startActivity(
                new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        });
    button(
        c,
        "精确提醒权限",
        () -> {
          if (Build.VERSION.SDK_INT >= 31)
            startActivity(
                new Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:" + getPackageName())));
          else toast("当前系统无需单独申请");
        });
    button(
        c,
        "重试提醒调度",
        () ->
            work(
                () -> {
                  Reminders.reconcile(this, true);
                  return true;
                },
                v -> refresh()));
    button(
        c,
        "新增约两分钟后提醒自测",
        () -> {
          long now = Time.now();
          Event e = new Event(UUID.randomUUID().toString(), "提醒自测", "本机", now + 3, now + 10, 0, 1);
          Planner.Change cmd = new Planner.Change(e, state.revision, null);
          work(
              () -> Planner.preview(repo.load(), cmd, Time.now()),
              p -> {
                new AlertDialog.Builder(this)
                    .setTitle("将创建一条自测活动")
                    .setMessage("最晚出发 " + Time.format(e.departure()) + "。请锁屏观察，记录实际看到的时间。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton(
                        "创建",
                        (d, w) ->
                            work(
                                () -> {
                                  repo.commit(p, false);
                                  Reminders.reconcile(this, false);
                                  return true;
                                },
                                v -> refresh()))
                    .show();
              });
        });
    LinearLayout qq = card();
    text(qq, "QQ 官方 Bot", 18, true);
    text(qq, "先配置收件服务，绑定须在 QQ 和本机各确认一次。开启后自动接收新消息，系统省电策略可能延迟同步。", 14, false);
    button(qq, "配置收件服务地址", this::configureQq);
    button(qq, "开始绑定 QQ", this::beginPairing);
    button(qq, "检查绑定 / 输入 QQ 校验码", this::checkPairing);
    automationButton(qq);
    button(
        qq,
        "绑定过期或手机重装后的恢复",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("从本人 QQ 撤销旧绑定")
                .setMessage("先在 QQ 私聊机器人发送 /unipilot 解绑。收到解绑回执后，可清除本机凭据并重新发起。此按钮仅清本机凭据。")
                .setNegativeButton("返回", null)
                .setPositiveButton(
                    "已在 QQ 解绑，清除本机凭据",
                    (d, w) ->
                        work(
                            () -> {
                              QqSyncService.disable(this);
                              settings.set("deviceToken", "");
                              return true;
                            },
                            v -> toast("可重新发起绑定")))
                .show());
    button(
        qq,
        "解除 QQ 绑定",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("解除绑定")
                .setMessage("服务端停止投递并删除未领取文字，本机已保存的文字保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                    "解绑",
                    (d, w) ->
                        work(
                            () -> {
                              new QqInboxClient(settings, repo).unbind();
                              QqSyncService.disable(this);
                              return true;
                            },
                            v -> toast("已解绑")))
                .show());
    LinearLayout ai = card();
    text(ai, BuildConfig.DEMO ? "演示版 · 已预置阿里云模型" : "本机理解与可选云模型", 18, true);
    text(
        ai,
        BuildConfig.DEMO
            ? "可在此替换预置模型。清除本机配置后需重新填写。"
            : "可选的 Chat Completions 兼容接口。密钥保存在本机 Keystore 保护的设置中，每次发送片段另行确认。",
        14,
        false);
    button(ai, "配置模型接口", this::configureModel);
    button(
        ai,
        "清除本机模型配置",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("清除模型地址和密钥？")
                .setNegativeButton("保留", null)
                .setPositiveButton(
                    "清除",
                    (d, w) ->
                        work(
                            () -> {
                              settings.set("modelConfig", "");
                              return true;
                            },
                            v -> toast("本机模型配置已清除")))
                .show());
    LinearLayout demo = card();
    text(demo, "开发与验证", 18, true);
    text(demo, "C / PSI 尚未接入本版 Android 业务。示例通知为合成材料，不代表 QQ 已联通或真实试用。", 14, false);
    button(
        demo,
        "在空白日程载入明日合成案例",
        () ->
            work(
                () -> {
                  State s = repo.load();
                  if (!s.events.isEmpty()
                      || !s.tasks.isEmpty()
                      || !s.fixed.isEmpty()
                      || !s.inbox.isEmpty()
                      || !s.availability.isEmpty())
                    throw new IllegalStateException("已有数据，请使用空白安装或明确清空后再载入");
                  State seeded = Demo.create(Time.today().plusDays(1));
                  seeded.log("载入明日合成案例", Time.now());
                  repo.save(seeded, s.revision, false);
                  Reminders.reconcile(this, false);
                  return true;
                },
                v -> {
                  page = 1;
                  refresh();
                }));
    button(
        demo,
        "清空本机日程与收件箱",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("永久删除本机日程？")
                .setMessage("会删除本机安排、文字和记录并取消本 App 提醒。模型配置和 QQ 绑定保留，服务端未领取消息不会因此删除。")
                .setNegativeButton("保留", null)
                .setPositiveButton(
                    "删除",
                    (d, w) ->
                        work(
                            () -> {
                              State s = repo.load();
                              State cleared = repo.save(new State(), s.revision, false);
                              Reminders.cancelAll(this, s);
                              return cleared;
                            },
                            s -> refresh()))
                .show());
  }

  private void configureQq() {
    work(
        () -> settings.get("qqUrl"),
        old -> {
          LinearLayout box = column();
          EditText url =
              field(box, "服务地址（HTTPS，本机调试可用回环地址）", old.isEmpty() ? "http://10.0.2.2:8787" : old);
          form(
              "QQ 收件服务",
              box,
              "保存",
              d -> {
                String next = value(url);
                Network.validate(next, true);
                work(
                    () -> {
                      String token = settings.get("deviceToken");
                      if (!token.trim().isEmpty() && !next.equals(old))
                        throw new IllegalStateException("请先从原服务解绑，再更换地址");
                      settings.set("qqUrl", next);
                      return true;
                    },
                    v -> {
                      d.dismiss();
                      toast("已保存地址，尚未验证连通");
                    });
              });
        });
  }

  private void beginPairing() {
    work(
        () -> {
          if (!settings.get("deviceToken").isEmpty()) {
            JsonObject status = new QqInboxClient(settings, repo).status();
            if (!"EXPIRED".equals(status.get("status").getAsString()))
              throw new IllegalStateException("已有绑定请求，请先检查状态");
            QqSyncService.disable(this);
            settings.set("deviceToken", "");
          }
          return new QqInboxClient(settings, repo).beginPairing();
        },
        result ->
            new AlertDialog.Builder(this)
                .setTitle("在 QQ 私聊机器人发送")
                .setMessage(
                    "绑定 "
                        + result.get("code").getAsString()
                        + "\n\n有效期五分钟。然后返回本机检查绑定，并输入 QQ 端收到的六位校验码。")
                .setPositiveButton("知道了", null)
                .show());
  }

  private void checkPairing() {
    work(
        () -> new QqInboxClient(settings, repo).status(),
        result -> {
          String status = result.get("status").getAsString();
          if ("BOUND".equals(status)) {
            if (!QqSyncService.enabled(this)) enableQq();
            else toast("已绑定，自动安排已开启");
            return;
          }
          if ("EXPIRED".equals(status)) {
            work(
                () -> {
                  QqSyncService.disable(this);
                  settings.set("deviceToken", "");
                  return true;
                },
                v -> toast("已过期，可重新发起绑定"));
            return;
          }
          if ("WAITING_QQ".equals(status)) {
            new AlertDialog.Builder(this)
                .setTitle("等待 QQ 绑定消息")
                .setMessage("请发送\n绑定 " + result.get("code").getAsString())
                .setPositiveButton("知道了", null)
                .show();
            return;
          }
          LinearLayout box = column();
          EditText code = field(box, "输入自己刚从 QQ 机器人收到的六位校验码", "", InputType.TYPE_CLASS_NUMBER);
          form(
              "确认是本人 QQ",
              box,
              "确认绑定",
              d ->
                  work(
                      () -> {
                        new QqInboxClient(settings, repo).confirm(value(code));
                        return true;
                      },
                      v -> {
                        d.dismiss();
                        enableQq();
                      }));
        });
  }

  void configureModel() {
    work(
        () -> settings.model(),
        old -> {
          LinearLayout box = column();
          EditText url = field(box, "OpenAI 兼容 HTTPS Base URL 或完整接口", old.endpoint);
          EditText model = field(box, "模型名称", old.model);
          EditText key =
              field(
                  box,
                  "API 密钥（留空保留已有值）",
                  "",
                  InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
          key.setSaveEnabled(false);
          key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
          text(box, "填写自己的 HTTPS 模型服务地址、模型名和密钥。演示版已预置的配置可以在这里替换。", 14, false);
          form(
              "模型配置",
              box,
              "保存",
              d -> {
                String target = StudyCloud.endpoint(value(url)),
                    name = value(model),
                    secret = value(key);
                Network.validate(target, false);
                if (name.isEmpty()) throw new IllegalArgumentException("请填写模型名称");
                if (!old.endpoint.equals(target) && secret.isEmpty())
                  throw new IllegalArgumentException("更换服务地址时请显式提供该服务密钥");
                work(
                    () -> {
                      settings.model(
                          new cn.unipilot.app.Settings.ModelConfig(
                              target, name, secret.isEmpty() ? old.key : secret));
                      return true;
                    },
                    v -> {
                      d.dismiss();
                      toast("已保存，尚未进行实际模型请求");
                    });
              });
        });
  }

  void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }
}
