package cn.unipilot.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.speech.RecognizerIntent;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import cn.unipilot.app.databinding.ActivityMainBinding;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Model.Window;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class MainActivity extends Activity {
  private ActivityMainBinding ui;
  private SecretaryController controller;
  private Runnable observer;
  private LocalDate day = Time.today();
  static final int CHAT = 0, CALENDAR = 1, TASKS = 2, SETTINGS = 3;
  private int page;
  private TaskPanel tasks;
  private OfflineVoice speech;
  private final VoiceReader reader = new VoiceReader(this);
  private String reminderKey;
  private boolean askedForNotifications;
  private boolean importedNotifications;
  private int renderedMessages = -1;
  private String displayedCheck = "";
  private final Runnable progressTick =
      new Runnable() {
        public void run() {
          Event e = controller.checkIn();
          String key = e == null ? "" : CheckIns.key(e);
          if (page == CHAT && !displayedCheck.equals(key) && !controller.busy) renderMessages();
          if (!controller.busy) QqSyncService.foreground(MainActivity.this, controller::refresh);
          ui.root.postDelayed(this, 60000);
        }
      };
  private final Set<String> expandedProjects = new HashSet<>();
  private static final int VOICE = 821;
  final int ink = Color.rgb(22, 60, 47), green = Color.rgb(32, 94, 70);

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    ui = ActivityMainBinding.inflate(getLayoutInflater());
    setContentView(ui.getRoot());
    Object retained = getLastNonConfigurationInstance();
    controller =
        retained instanceof SecretaryController
            ? (SecretaryController) retained
            : new SecretaryController(this);
    if (saved != null) {
      page = saved.getInt("page");
      day = LocalDate.parse(saved.getString("day", Time.today().toString()));
    }
    ui.root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          int top, bottom;
          if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            top = bars.top;
            bottom = bars.bottom;
          } else {
            top = insets.getSystemWindowInsetTop();
            bottom = insets.getSystemWindowInsetBottom();
          }
          v.setPadding(0, top, 0, bottom);
          return insets;
        });
    ui.sendMessage.setBackground(shape(green, 12));
    ui.composer.setBackground(shape(Color.WHITE, 14));
    ui.selectedTime.setBackground(shape(Color.rgb(229, 241, 231), 10));
    ui.sendMessage.setOnClickListener(
        v -> {
          String value = ui.composer.getText().toString();
          if (value.trim().isEmpty() && controller.picture == null) return;
          if (value.trim().length() > 12000) {
            toast("请把文字精简到 12000 字以内");
            return;
          }
          closePanel();
          if (controller.loading || controller.busy) return;
          controller.send(value);
          ui.composer.setText("");
        });
    ui.microphone.setOnClickListener(v -> voice());
    tasks = new TaskPanel(this, controller, ui.tasksContent);
    ui.chatTab.setOnClickListener(v -> navigate(CHAT));
    ui.calendarTab.setOnClickListener(v -> navigate(CALENDAR));
    ui.tasksTab.setOnClickListener(v -> navigate(TASKS));
    ui.preferencesTab.setOnClickListener(v -> navigate(SETTINGS));
    ui.addAttachment.setOnClickListener(
        v -> {
          hideKeyboard();
          ui.attachmentPanel.setVisibility(
              ui.attachmentPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
    ui.composer.setOnClickListener(v -> closePanel());
    ui.planTrip.setOnClickListener(
        v -> {
          closePanel();
          startActivity(new Intent(this, TripActivity.class));
        });
    ui.pickOcr.setOnClickListener(v -> pick(ChatAttachment.OCR));
    ui.extractImage.setOnClickListener(
        v -> {
          if (controller.picture != null) recognize(null, controller.picture);
        });
    ui.pickImage.setOnClickListener(v -> pick(ChatAttachment.IMAGE));
    ui.pickExcerpt.setOnClickListener(v -> pick(ChatAttachment.EXCERPT));
    ui.pickFile.setOnClickListener(v -> pick(ChatAttachment.FILE));
    ui.pickPlan.setOnClickListener(v -> pick(ChatAttachment.PLAN));
    ui.pickCourses.setOnClickListener(
        v -> {
          closePanel();
          startActivity(new Intent(this, TimetableActivity.class).putExtra("pick", true));
        });
    ui.removeImage.setOnClickListener(
        v -> {
          controller.picture = null;
          showPicture();
        });
    ui.imagePreview.setOnClickListener(
        v -> {
          if (controller.picture == null) return;
          ImageView view = new ImageView(this);
          view.setImageBitmap(controller.picture.image);
          view.setAdjustViewBounds(true);
          new AlertDialog.Builder(this)
              .setTitle("待发送图片")
              .setView(view)
              .setPositiveButton("返回", null)
              .show();
        });
    ui.previousDay.setOnClickListener(
        v -> {
          day = day.minusDays(1);
          renderCalendar();
        });
    ui.nextDay.setOnClickListener(
        v -> {
          day = day.plusDays(1);
          renderCalendar();
        });
    ui.dateTitle.setOnClickListener(
        v -> {
          day = Time.today();
          renderCalendar();
        });
    ui.selectedTime.setOnClickListener(v -> controller.clearSelection());
    ui.more.setOnClickListener(v -> menu());
    observer = this::render;
    controller.attach(observer);
    Intent launch = getIntent();
    if (Intent.ACTION_SEND.equals(launch.getAction()) && "text/plain".equals(launch.getType())) {
      String text = launch.getStringExtra(Intent.EXTRA_TEXT);
      if (text != null) ui.composer.setText(getString(R.string.forwarded_message, text));
      launch.setAction(null);
    } else openReminder(launch);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (controller != null) controller.refresh();
    QqSyncService.foreground(this, controller::refresh);
    ui.root.postDelayed(progressTick, 60000);
  }

  @Override
  protected void onPause() {
    reader.stop();
    ui.root.removeCallbacks(progressTick);
    if (speech != null) speech.cancel();
    controller.saveInput(ui.composer.getText().toString());
    controller.saveDraft();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    if (controller.listener == observer) controller.listener = null;
    super.onDestroy();
  }

  @Override
  public Object onRetainNonConfigurationInstance() {
    controller.saveInput(ui.composer.getText().toString());
    return controller;
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putInt("page", page);
    out.putString("day", day.toString());
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    openReminder(intent);
  }

  private void openReminder(Intent intent) {
    if (CheckInManager.OPEN.equals(intent.getAction())) {
      intent.setAction(null);
      page = CHAT;
      controller.refresh();
      render();
    }
    if (intent.getBooleanExtra("showCalendar", false)) {
      page = 1;
      String date = intent.getStringExtra("calendarDate");
      if (date != null) day = LocalDate.parse(date);
      importedNotifications = intent.getBooleanExtra("askNotifications", false);
      intent.removeExtra("showCalendar");
      render();
    }
    if (Reminders.OPEN.equals(intent.getAction())) {
      page = 1;
      String key = intent.getStringExtra("reminderKey");
      reminderKey = key;
      for (Event e : controller.state.events)
        if ((e.id + "/" + e.version).equals(key))
          day = LocalDate.parse(Time.format(e.start).substring(0, 10));
      intent.setAction(null);
      render();
    }
  }

  int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  GradientDrawable shape(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  TextView text(LinearLayout parent, String value, int size, int color, boolean bold) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    if (bold) view.setTypeface(null, Typeface.BOLD);
    view.setPadding(0, dp(4), 0, dp(4));
    parent.addView(view);
    return view;
  }

  Button button(LinearLayout parent, String label, Runnable click, boolean primary) {
    Button b = new Button(this);
    b.setAllCaps(false);
    b.setText(label);
    b.setTextSize(15);
    b.setMinHeight(dp(46));
    b.setBackground(shape(primary ? green : Color.rgb(232, 241, 232), 12));
    b.setTextColor(primary ? Color.WHITE : green);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(48));
    p.topMargin = dp(8);
    parent.addView(b, p);
    b.setOnClickListener(v -> click.run());
    b.setEnabled(!controller.busy);
    return b;
  }

  private void render() {
    if (ui == null) return;
    if (!controller.loading && reminderKey != null) {
      int slash = reminderKey.lastIndexOf('/');
      Event event =
          slash < 0 ? null : controller.state.reminderEvent(reminderKey.substring(0, slash));
      if (event != null && (event.id + "/" + event.version).equals(reminderKey)) {
        day = LocalDate.parse(Time.format(event.start).substring(0, 10));
      }
      reminderKey = null;
    }
    if (!controller.loading
        && !askedForNotifications
        && Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        && (importedNotifications
            || controller.state.alarms.stream()
                .anyMatch(
                    a ->
                        Planner.reminderIsCurrent(controller.state, a.eventId, a.version)
                            && controller.state.reminderEvent(a.eventId).start > Time.now()))) {
      askedForNotifications = true;
      importedNotifications = false;
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 921);
    }
    View[] pages = {ui.chatPage, ui.calendarPage, ui.tasksPage, ui.preferencesPage};
    Button[] tabs = {ui.chatTab, ui.calendarTab, ui.tasksTab, ui.preferencesTab};
    for (int i = 0; i < tabs.length; i++) {
      boolean active = i == page;
      pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
      tabs[i].setSelected(active);
      tabs[i].setBackground(shape(active ? Color.rgb(230, 241, 230) : Color.WHITE, 12));
      tabs[i].setTextColor(active ? green : Color.rgb(98, 115, 108));
      androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
          tabs[i], android.content.res.ColorStateList.valueOf(tabs[i].getCurrentTextColor()));
    }
    boolean ready = !controller.busy && !controller.loading;
    ui.sendMessage.setEnabled(ready);
    ui.addAttachment.setEnabled(ready);
    ui.extractImage.setEnabled(ready);
    ui.microphone.setEnabled(ready);
    ui.more.setVisibility(page == CHAT ? View.VISIBLE : View.GONE);
    ui.pageTitle.setText(page == CHAT ? "UniPilot" : tabs[page].getText());
    String[] subtitles = {"你的学习生活秘书", "按日期查看安排", "按截止时间规划，按进度推进", "个人偏好与数据管理"};
    ui.secretarySubtitle.setText(controller.status.isEmpty() ? subtitles[page] : controller.status);
    showPicture();
    if (ui.composer.getText().length() == 0 && !controller.memory.input.isEmpty())
      ui.composer.setText(controller.memory.input);
    Window selected = controller.selected();
    ui.selectedTime.setVisibility(selected == null ? View.GONE : View.VISIBLE);
    if (selected != null)
      ui.selectedTime.setText(
          getString(
              R.string.selected_time_format,
              Time.format(selected.start),
              Time.clock(selected.end)));
    if (page == CHAT) renderMessages();
    else if (page == CALENDAR) renderCalendar();
    else if (page == TASKS) tasks.draw();
    else preferences();
  }

  private void optionButton(String label, Runnable click, boolean recommended) {
    Button choice = button(ui.chatMessages, label, click, recommended);
    choice.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
    choice.setPadding(dp(12), dp(10), dp(12), dp(10));
  }

  private LinearLayout actionRow(LinearLayout parent) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBaselineAligned(false);
    row.setPadding(0, dp(8), 0, 0);
    parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  private Button action(LinearLayout row, String label, Runnable click, boolean primary) {
    Button choice = button(row, label, click, primary);
    choice.setTextSize(14);
    choice.setMinWidth(0);
    choice.setPadding(dp(4), dp(8), dp(4), dp(8));
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
    choice.setMinHeight(dp(48));
    if (row.getChildCount() > 1) p.setMarginStart(dp(8));
    choice.setLayoutParams(p);
    return choice;
  }

  private static String dayLabel(long at) {
    LocalDate date = LocalDate.parse(Time.format(at).substring(0, 10));
    if (date.equals(Time.today())) return "今天";
    if (date.equals(Time.today().plusDays(1))) return "明天";
    return date.format(DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA));
  }

  private void proposalCard(ScheduleForm.Draft draft) {
    LinearLayout box = card(ui.chatMessages);
    try {
      Event e = draft.read();
      text(box, e.title, 17, ink, true);
      Event original = controller.batch.originalEdit();
      if (original != null) {
        text(
            box,
            "原时间  " + Time.format(original.start) + " – " + Time.clock(original.end),
            14,
            Color.rgb(99, 111, 104),
            false);
        text(box, "改为", 13, green, true);
      }
      String end =
          Time.format(e.start).substring(0, 10).equals(Time.format(e.end).substring(0, 10))
              ? Time.clock(e.end)
              : Time.format(e.end);
      text(box, dayLabel(e.start) + "   " + Time.clock(e.start) + " – " + end, 18, green, true);
      String detail = (e.end - e.start) + " 分钟";
      if (!e.location.isEmpty()) detail += "  ·  " + e.location;
      if (e.origin.lead > 0) detail += "  ·  提前 " + e.origin.lead + " 分钟提醒";
      text(box, detail, 14, ink, false);
      if (e.origin.deadline > 0)
        text(box, "截止 " + Time.format(e.origin.deadline), 14, green, false);
    } catch (IllegalArgumentException invalid) {
      draft.expanded = true;
    }
    button(
        box,
        draft.expanded ? "收起修改" : "编辑时间与详情",
        () -> {
          draft.expanded = !draft.expanded;
          if (!draft.expanded)
            try {
              draft.read();
            } catch (IllegalArgumentException ex) {
              draft.expanded = true;
              toast(ex.getMessage());
              return;
            }
          renderMessages();
        },
        false);
    ScheduleForm form = new ScheduleForm(this, draft, !controller.busy, true);
    form.setVisibility(draft.expanded ? View.VISIBLE : View.GONE);
    box.addView(form, new LinearLayout.LayoutParams(-1, -2));
  }

  private void renderMessages() {
    ui.chatMessages.removeAllViews();
    List<Secretary.Message> messages = controller.memory.messages;
    if (messages.isEmpty() && !controller.loading) {
      LinearLayout welcome = column();
      welcome.setPadding(dp(4), dp(24), dp(4), dp(12));
      ui.chatMessages.addView(welcome);
      int hour = Integer.parseInt(Time.clock(Time.now()).substring(0, 2));
      String greeting = hour < 6 ? "夜深了" : hour < 12 ? "早上好" : hour < 18 ? "下午好" : "晚上好";
      text(
          welcome,
          Time.today().format(DateTimeFormatter.ofPattern("M月d日   EEEE", Locale.CHINA)),
          14,
          green,
          true);
      text(welcome, greeting + "，今天想做什么？", 23, ink, true);
      text(welcome, "说个大概就行，时间和细节我们一起定。", 15, Color.rgb(76, 100, 87), false);
      LinearLayout actions = actionRow(welcome);
      action(
          actions,
          "今日简报",
          () -> controller.localMessage(CheckIns.brief(controller.state, Time.now(), false, true)),
          false);
      action(actions, "安排任务", controller::promptTask, false);
      action(actions, "我的偏好", () -> ProfileDialog.open(this, controller), false);
      if (controller.state.events.isEmpty() && !controller.busy) {
        TextView help = text(welcome, "试着这样说", 14, green, true);
        help.setPadding(0, dp(28), 0, dp(4));
        for (String example : new String[] {"明天下午三点读论文一小时", "周五前写完实验报告，帮我分几天安排", "记住，我喜欢晚上读论文"}) {
          Button sample =
              button(
                  welcome,
                  example,
                  () -> {
                    if (ui.composer.length() > 0) {
                      toast("输入框里还有内容，请先保留或清空。");
                      return;
                    }
                    ui.composer.setText(example);
                    ui.composer.setSelection(example.length());
                    ui.composer.requestFocus();
                  },
                  false);
          sample.setBackground(shape(Color.WHITE, 14));
          sample.setTextColor(ink);
          sample.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
          sample.setPadding(dp(14), dp(12), dp(14), dp(12));
          sample.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        }
      }
    }
    long previous = 0;
    for (Secretary.Message m : messages) {
      boolean user = "user".equals(m.role);
      if (m.at > 0 && (previous == 0 || m.at - previous >= 15)) {
        TextView time =
            text(
                ui.chatMessages,
                dayLabel(m.at) + "   " + Time.clock(m.at),
                12,
                Color.rgb(94, 113, 99),
                false);
        time.setGravity(Gravity.CENTER);
        time.setPadding(0, dp(6), 0, dp(12));
      }
      previous = m.at;
      TextView bubble = new TextView(this);
      bubble.setText(m.text);
      bubble.setTextSize(16);
      bubble.setLineSpacing(dp(3), 1);
      bubble.setTextColor(user ? Color.WHITE : ink);
      bubble.setTextIsSelectable(true);
      bubble.setPadding(dp(15), dp(11), dp(15), dp(11));
      bubble.setBackground(shape(user ? green : Color.WHITE, 16));
      bubble.setMaxWidth(getResources().getDisplayMetrics().widthPixels - dp(68));
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
      p.gravity = user ? Gravity.END : Gravity.START;
      p.bottomMargin = dp(12);
      ui.chatMessages.addView(bubble, p);
      if (!user)
        bubble.setOnLongClickListener(
            v -> {
              reader.preview(m.text, this::voice);
              return true;
            });
      if (user && !m.localOnly && !m.text.startsWith("[")) {
        bubble.setOnLongClickListener(
            v -> {
              if (controller.busy) return true;
              new AlertDialog.Builder(this)
                  .setItems(
                      new String[] {"重新编辑", "复制文字"},
                      (d, i) -> {
                        if (i == 0) {
                          if (ui.composer.length() > 0) {
                            toast("输入框里还有内容，请先保留或清空。");
                            return;
                          }
                          ui.composer.setText(m.text);
                          ui.composer.setSelection(m.text.length());
                          ui.composer.requestFocus();
                          ui.composer.post(
                              () ->
                                  getSystemService(InputMethodManager.class)
                                      .showSoftInput(
                                          ui.composer, InputMethodManager.SHOW_IMPLICIT));
                        } else
                          getSystemService(ClipboardManager.class)
                              .setPrimaryClip(ClipData.newPlainText("消息", m.text));
                      })
                  .show();
              return true;
            });
      }
    }
    if (controller.busy) {
      LinearLayout row = actionRow(ui.chatMessages);
      TextView status =
          text(
              row,
              controller.status.isEmpty() ? "我想想…" : controller.status + "…",
              14,
              green,
              false);
      status.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 2));
      status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
      if (controller.readingFile())
        action(row, "取消读取", controller::cancelReading, false).setEnabled(true);
      if (controller.canStop())
        action(row, "停止等待", controller::stopWaiting, false).setEnabled(true);
    }
    if (!controller.busy && QqSyncService.enabled(this)) {
      long pending =
          controller.state.inbox.stream()
              .filter(i -> i.id.startsWith("qq:") && "待处理".equals(i.state))
              .count();
      if (pending > 0)
        button(ui.chatMessages, "QQ 有 " + pending + " 条消息待核对", () -> tools(1), false);
    }
    int reviewTop = ui.chatMessages.getChildCount();
    if (!controller.changes.choices.isEmpty() && !controller.busy) {
      for (String label : controller.changes.choices.keySet())
        optionButton(label, () -> controller.changes.choose(label), false);
      button(ui.chatMessages, "先不改", controller.changes::dismiss, false);
    } else if (controller.batch != null && controller.batch.isShift()) {
      text(ui.chatMessages, "核对这次调整", 19, ink, true);
      for (Event e : controller.batch.entries()) {
        Event before = controller.batch.beforeShift(e.id);
        LinearLayout box = card(ui.chatMessages);
        text(box, e.title, 16, ink, true);
        text(
            box,
            "原来  "
                + dayLabel(before.start)
                + " "
                + Time.clock(before.start)
                + " – "
                + Time.clock(before.end),
            14,
            Color.DKGRAY,
            false);
        text(
            box,
            "改为  " + dayLabel(e.start) + " " + Time.clock(e.start) + " – " + Time.clock(e.end),
            16,
            green,
            true);
      }
      String warning = controller.loadWarning();
      if (!warning.isEmpty()) text(ui.chatMessages, warning, 14, Color.rgb(159, 76, 34), true);
      if (!controller.reviewError.isEmpty())
        text(ui.chatMessages, controller.reviewError, 15, Color.rgb(170, 50, 40), false);
      LinearLayout row = actionRow(ui.chatMessages);
      action(row, "保留原日程", controller::keepCalendar, false);
      action(row, "确认调整", controller::commit, true);
    } else if (controller.batch != null) {
      boolean projects =
          controller.review.stream()
              .anyMatch(d -> d.original.origin != null && d.original.origin.projectTask);
      Event cancellation = controller.batch.cancellation();
      if (cancellation != null) {
        LinearLayout removed = card(ui.chatMessages);
        text(removed, "待取消 · " + cancellation.title, 18, Color.rgb(161, 65, 36), true);
        text(
            removed,
            Time.format(cancellation.start)
                + "–"
                + Time.clock(cancellation.end)
                + "\n确认后同时取消这一次的提醒。",
            15,
            ink,
            false);
      }
      if (!controller.review.isEmpty())
        text(
            ui.chatMessages,
            controller.batch.isRecovery() ? "确认补排" : projects ? "确认任务安排" : "待确认的安排",
            19,
            ink,
            true);
      Set<String> shown = new HashSet<>();
      for (ScheduleForm.Draft draft : controller.review) {
        if (draft.original.origin != null && draft.original.origin.projectTask) {
          String group = draft.original.origin.group;
          if (shown.add(group)) {
            List<ScheduleForm.Draft> steps = new ArrayList<>();
            for (ScheduleForm.Draft other : controller.review)
              if (other.original.origin != null && group.equals(other.original.origin.group))
                steps.add(other);
            projectCard(group, steps);
          }
        } else {
          proposalCard(draft);
        }
      }
      if (!controller.review.isEmpty()) {
        String warning = controller.loadWarning();
        if (!warning.isEmpty()) text(ui.chatMessages, warning, 14, Color.rgb(159, 76, 34), true);
        button(
            ui.chatMessages,
            "为什么这样排",
            () ->
                new AlertDialog.Builder(this)
                    .setTitle("安排依据")
                    .setMessage(controller.explanation())
                    .setPositiveButton("知道了", null)
                    .show(),
            false);
      }
      if (!controller.reviewError.isEmpty())
        text(ui.chatMessages, controller.reviewError, 14, Color.rgb(170, 50, 40), false);
      if (controller.batch.originalEdit() != null) {
        LinearLayout row = actionRow(ui.chatMessages);
        action(row, "保留原日程", controller::keepCalendar, false);
        action(row, "确认改期", controller::commit, true);
      } else if (cancellation == null) {
        LinearLayout row = actionRow(ui.chatMessages);
        action(row, "重新规划", controller::regenerate, false);
        action(row, "就这样安排", controller::commit, true);
      } else {
        button(
            ui.chatMessages,
            controller.review.isEmpty() ? "确认取消这项日程" : "确认取消并保存新安排",
            controller::commit,
            true);
        button(ui.chatMessages, "保留原日程", controller::keepCalendar, false);
        if (!controller.review.isEmpty())
          button(ui.chatMessages, "重新规划", controller::regenerate, false);
      }
      if (controller.batch.isRecovery())
        button(ui.chatMessages, "取消补排", controller::cancelRecovery, false);
    } else if (!controller.busy && !controller.cancellationChoices.isEmpty()) {
      for (Event e : controller.cancellationChoices) {
        optionButton(
            e.title
                + " · "
                + Time.format(e.start)
                + "–"
                + Time.clock(e.end)
                + (e.location == null || e.location.isEmpty() ? "" : " · " + e.location),
            () -> controller.cancelAndPlan(e),
            false);
      }
      button(ui.chatMessages, "保留原日程", controller::keepCalendar, false);
    } else if (!controller.busy && controller.memory.followUp != null) {
      if (controller.memory.followUp.pending && controller.memory.followUp.eventId != null) {
        for (int minutes : new int[] {15, 30, 60})
          button(
              ui.chatMessages,
              "还差 " + minutes + " 分钟",
              () -> controller.send(minutes + "分钟"),
              false);
      }
      if (controller.memory.followUp.minutes > 0)
        button(ui.chatMessages, "重新规划", controller::regenerate, false);
      button(ui.chatMessages, "取消补排", controller::cancelRecovery, false);
    } else if (!controller.busy
        && !controller.memory.pending.isEmpty()
        && Secretary.missing(controller.memory.pending).isEmpty()) {
      for (Replanning.Option option : controller.options)
        optionButton(
            option.label, () -> controller.useOption(option), option == controller.options.get(0));
      button(ui.chatMessages, "重新规划", controller::regenerate, false);
    }
    if (!controller.busy) {
      if (controller.memory.retryFile)
        button(ui.chatMessages, "重新选择文件", () -> pick(ChatAttachment.EXCERPT), false);
      if (controller.memory.staged != null) {
        LinearLayout box = card(ui.chatMessages);
        text(box, "仅在本机 · " + controller.memory.staged.content.length() + " 字", 15, green, true);
        LinearLayout row = actionRow(box);
        action(row, "移除文件", () -> controller.removeMaterial(true), false);
        action(row, "选择段落", () -> ExcerptDialog.open(this, controller), true);
      }
      if (controller.memory.document != null) {
        LinearLayout row = actionRow(ui.chatMessages);
        text(row, controller.memory.document.once ? "选段待重试" : "后续消息将附带资料", 13, green, false)
            .setLayoutParams(new LinearLayout.LayoutParams(0, -2, 2));
        action(row, "移除资料", () -> controller.removeMaterial(false), false);
      }
    }
    Dialogue.Question question = controller.question();
    if (question != null && controller.picture == null) {
      LinearLayout replies = actionRow(ui.chatMessages);
      for (String label : question.options)
        action(replies, label, () -> controller.send(label), false);
    }
    Event check = controller.checkIn();
    boolean newCheck = check != null && !CheckIns.key(check).equals(displayedCheck);
    displayedCheck = check == null ? "" : CheckIns.key(check);
    if (check != null) {
      LinearLayout follow = card(ui.chatMessages);
      text(follow, "刚才的「" + check.title + "」完成了吗？", 17, ink, true);
      LinearLayout top = actionRow(follow), bottom = actionRow(follow);
      action(top, "已完成", () -> controller.change(check, true), true);
      action(top, "还差一点", () -> controller.remaining(check, 0), false);
      action(
          bottom, "没开始", () -> controller.remaining(check, (int) (check.end - check.start)), false);
      action(
          bottom, "这次不再问", () -> controller.updateChecks(p -> p.dismiss(check, Time.now())), false);
    } else if (controller.checks.enabled
        && messages.isEmpty()
        && !controller.busy
        && !controller.loading
        && !controller.state.events.isEmpty()) {
      LinearLayout morning = card(ui.chatMessages);
      text(morning, "今日简报", 14, green, true);
      text(morning, CheckIns.brief(controller.state, Time.now(), false, false), 16, ink, false);
    }
    if (controller.retryable && !controller.busy)
      button(ui.chatMessages, "重试", controller::retry, false);
    if (renderedMessages != messages.size() || newCheck && ui.composer.length() == 0) {
      renderedMessages = messages.size();
      ui.chatScroll.post(
          () -> {
            if (controller.batch != null && reviewTop < ui.chatMessages.getChildCount())
              ui.chatScroll.smoothScrollTo(0, ui.chatMessages.getChildAt(reviewTop).getTop());
            else ui.chatScroll.fullScroll(messages.isEmpty() ? View.FOCUS_UP : View.FOCUS_DOWN);
          });
    }
  }

  private void projectCard(String group, List<ScheduleForm.Draft> steps) {
    LinearLayout box = card(ui.chatMessages);
    text(box, steps.get(0).original.origin.project, 18, ink, true);
    long minutes = 0, deadline = Long.MAX_VALUE, finish = 0;
    Set<String> dates = new HashSet<>(), changed = new HashSet<>();
    for (ScheduleForm.Draft draft : steps) {
      Event e = draft.read();
      minutes += e.end - e.start;
      deadline = Math.min(deadline, e.origin.deadline);
      dates.add(Time.format(e.start).substring(0, 10));
      finish = Math.max(finish, e.end);
      changed.add(e.id);
    }
    boolean recovery = controller.batch.isRecovery();
    if (recovery)
      for (Event e : controller.state.events)
        if (e.active()
            && e.origin != null
            && group.equals(e.origin.group)
            && !changed.contains(e.id)) finish = Math.max(finish, e.end);
    text(box, "截止 " + Time.format(deadline), 14, green, true);
    text(
        box,
        (recovery ? "本次调整 " : "预计 ")
            + minutes
            + " 分钟 · "
            + steps.size()
            + " 个子任务 · "
            + dates.size()
            + " 天",
        14,
        ink,
        false);
    text(box, "预计完成 " + Time.format(finish), 14, ink, false);
    Origin info = steps.get(0).original.origin;
    if (info.exam || ProjectPlanner.isExam(info.project)) {
      long slack = deadline - finish;
      int reserve = controller.profile.examBufferHours;
      text(
          box,
          slack >= reserve * 60L
              ? "考前机动期约 " + (slack >= 1440 ? slack / 1440 + " 天" : slack / 60 + " 小时") + "（含已有日程）"
              : "考前机动不足 " + reserve + " 小时，建议核对复习量。",
          13,
          slack >= reserve * 60L ? green : Color.rgb(159, 76, 34),
          true);
    }
    text(box, "按内容与空档安排，预留用餐、任务切换和课程通勤。", 13, Color.GRAY, false);
    boolean expanded = recovery != expandedProjects.contains(group);
    button(
        box,
        expanded ? "收起子任务" : "查看 " + steps.size() + " 个子任务",
        () -> {
          if (!expandedProjects.add(group)) expandedProjects.remove(group);
          renderMessages();
        },
        false);
    if (expanded) for (ScheduleForm.Draft draft : steps) projectStep(box, draft);
  }

  private void projectStep(LinearLayout parent, ScheduleForm.Draft draft) {
    LinearLayout row = card(parent);
    text(row, draft.values.get(ScheduleForm.TITLE), 16, ink, true);
    text(row, stepRange(draft), 13, green, false);
    row.setEnabled(!controller.busy);
    row.setOnClickListener(
        v -> {
          ScheduleForm.Draft working = new ScheduleForm.Draft(draft.original);
          working.values.putAll(draft.values);
          ScrollView scroll = new ScrollView(this);
          LinearLayout box = column();
          scroll.addView(box);
          box.addView(new ScheduleForm(this, working, true, true));
          TextView error = text(box, "", 14, Color.rgb(170, 50, 40), false);
          AlertDialog editor =
              new AlertDialog.Builder(this)
                  .setTitle("修改子任务")
                  .setView(scroll)
                  .setNegativeButton("返回", null)
                  .setPositiveButton("应用修改", null)
                  .show();
          editor
              .getButton(AlertDialog.BUTTON_POSITIVE)
              .setOnClickListener(
                  b -> {
                    try {
                      Event changed = working.read();
                      if (changed.origin.deadline <= 0)
                        throw new IllegalArgumentException("请填写子任务截止时间");
                      draft.values.putAll(working.values);
                      controller.reviewError = "";
                      editor.dismiss();
                      renderMessages();
                    } catch (IllegalArgumentException ex) {
                      error.setText(ex.getMessage());
                    }
                  });
        });
  }

  private String stepRange(ScheduleForm.Draft draft) {
    String start = draft.values.get(ScheduleForm.START).trim();
    String end = draft.values.get(ScheduleForm.END).trim();
    return start
        + " – "
        + (end.length() == 16 && start.regionMatches(0, end, 0, 10) ? end.substring(11) : end)
        + "  ·  提前 "
        + draft.values.get(ScheduleForm.LEAD)
        + " 分钟  ·  编辑";
  }

  private static final class Slot {
    long start, end;
    String title, subtitle;
    Event event;
    boolean free;

    Slot(long a, long b, String title, String subtitle) {
      start = a;
      end = b;
      this.title = title;
      this.subtitle = subtitle;
    }
  }

  private void renderCalendar() {
    ui.dateTitle.setText(day.format(DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA)));
    ui.calendarDays.removeAllViews();
    LocalDate monday = day.minusDays(day.getDayOfWeek().getValue() - 1);
    String[] weekdays = {"一", "二", "三", "四", "五", "六", "日"};
    for (int i = 0; i < 7; i++) {
      LocalDate date = monday.plusDays(i);
      Button b = new Button(this);
      b.setText(getString(R.string.weekday_format, weekdays[i], date.getDayOfMonth()));
      b.setTextSize(13);
      b.setAllCaps(false);
      b.setPadding(0, 0, 0, 0);
      b.setContentDescription(date.toString());
      boolean picked = date.equals(day);
      b.setTextColor(picked ? Color.WHITE : ink);
      b.setBackground(shape(picked ? green : Color.TRANSPARENT, 12));
      ui.calendarDays.addView(b, new LinearLayout.LayoutParams(0, dp(56), 1));
      b.setOnClickListener(
          v -> {
            day = date;
            renderCalendar();
            ui.calendarScroll.scrollTo(0, 0);
          });
    }
    long begin = Time.at(day, 0, 0), end = begin + 1440, now = Time.now();
    List<Slot> slots = new ArrayList<>();
    for (Event e : controller.state.events)
      if (e.active() && e.start < end && e.end > begin) {
        Slot s =
            new Slot(
                e.departure(),
                e.end,
                e.title,
                (e.location.isEmpty() ? "" : e.location + " · ")
                    + reminderLabel(e)
                    + (ScheduleRules.course(e) ? " · 前后各留 10 分钟通勤" : ""));
        s.event = e;
        slots.add(s);
      }
    for (Fixed f : controller.state.fixed)
      if (f.window.start < end && f.window.end > begin)
        slots.add(new Slot(f.window.start, f.window.end, f.title, "课程或锁定时段 · 前后各留 10 分钟通勤"));
    for (Task t : controller.state.tasks)
      if (!t.completed)
        for (Window w : t.blocks)
          if (w.start < end && w.end > begin)
            slots.add(new Slot(w.start, w.end, t.title, "已排工作时段"));
    int count = slots.size();
    slots.add(new Slot(Time.at(day, 12, 0), Time.at(day, 13, 0), "午餐预留", "12:00–13:00 不安排工作与学习"));
    slots.add(new Slot(Time.at(day, 18, 0), Time.at(day, 19, 0), "晚餐预留", "18:00–19:00 不安排工作与学习"));
    for (Window free : Secretary.free(controller.state, day)) {
      long cursor = Math.max(free.start, now + 11);
      while (cursor < free.end) {
        long limit = Math.min(free.end, (Math.floorDiv(cursor, 120) + 1) * 120);
        if (limit - cursor < 15 && limit < free.end) {
          cursor = limit;
          continue;
        }
        Slot s = new Slot(cursor, limit, "空闲", "点击，和秘书安排这段时间");
        s.free = true;
        slots.add(s);
        cursor = limit;
      }
    }
    slots.sort(Comparator.comparingLong(s -> s.start));
    ui.calendarTimeline.removeAllViews();
    text(
        ui.calendarTimeline, count + " 项安排 · 空闲已预留用餐、切换与课程通勤", 13, Color.rgb(120, 137, 124), false);
    for (Slot s : slots) {
      LinearLayout row = new LinearLayout(this);
      row.setGravity(Gravity.TOP);
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
      rp.topMargin = dp(10);
      ui.calendarTimeline.addView(row, rp);
      TextView clock = new TextView(this);
      clock.setText(getString(R.string.clock_range_format, Time.clock(s.start), Time.clock(s.end)));
      clock.setTextColor(Color.rgb(121, 139, 124));
      clock.setTextSize(12);
      clock.setLineSpacing(dp(7), 1);
      clock.setPadding(0, dp(10), dp(8), 0);
      row.addView(clock, new LinearLayout.LayoutParams(dp(54), -2));
      LinearLayout block = new LinearLayout(this);
      block.setOrientation(LinearLayout.VERTICAL);
      block.setPadding(dp(14), dp(10), dp(12), dp(10));
      GradientDrawable background =
          shape(s.free ? Color.rgb(243, 247, 240) : Color.rgb(224, 238, 223), 12);
      if (s.free) background.setStroke(dp(1), Color.rgb(184, 204, 183), dp(6), dp(5));
      block.setBackground(background);
      block.setMinimumHeight(dp(76));
      row.addView(block, new LinearLayout.LayoutParams(0, -2, 1));
      text(block, s.title, 16, s.free ? green : ink, true);
      text(block, s.subtitle, 12, Color.rgb(111, 133, 116), false);
      if (s.free) {
        block.setContentDescription("空闲 " + Time.format(s.start) + " 至 " + Time.clock(s.end));
        block.setOnClickListener(
            v -> {
              if (controller.busy) {
                Toast.makeText(this, "等我回复这句，再来选时间。", Toast.LENGTH_SHORT).show();
                return;
              }
              controller.select(new Window(s.start, s.end));
              page = 0;
              render();
              ui.composer.requestFocus();
              ui.composer.post(
                  () ->
                      getSystemService(InputMethodManager.class)
                          .showSoftInput(ui.composer, InputMethodManager.SHOW_IMPLICIT));
            });
      } else
        block.setOnClickListener(
            v -> {
              if (s.event != null) event(s.event);
              else
                new AlertDialog.Builder(this)
                    .setTitle(s.title)
                    .setMessage(
                        Time.format(s.start) + " 至 " + Time.format(s.end) + "\n" + s.subtitle)
                    .setPositiveButton("知道了", null)
                    .show();
            });
    }
    if (slots.isEmpty()) text(ui.calendarTimeline, "这天还没有安排。回到对话，告诉我你想做什么。", 16, ink, false);
  }

  private String reminderLabel(Event event) {
    for (Alarm alarm : controller.state.alarms)
      if (alarm.eventId.equals(event.id)
          && alarm.version == event.version
          && !alarm.status.equals("已废止"))
        return "提前 " + (event.origin == null ? event.bufferMinutes : event.origin.lead) + " 分钟提醒";
    return "未设置提醒";
  }

  void event(Event e) {
    ScheduleForm.Draft draft = new ScheduleForm.Draft(e);
    boolean reminderEnabled = !reminderLabel(e).equals("未设置提醒");
    LinearLayout content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    ScheduleForm form = new ScheduleForm(this, draft, true, reminderEnabled);
    content.addView(form);
    TextView error = text(content, "", 14, Color.rgb(170, 50, 40), false);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(content);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("修改日程")
            .setView(scroll)
            .setPositiveButton("保存修改", null)
            .setNeutralButton("更多操作", null)
            .setNegativeButton("返回", null)
            .create();
    dialog.show();
    dialog
        .getButton(AlertDialog.BUTTON_NEUTRAL)
        .setOnClickListener(
            v ->
                new AlertDialog.Builder(this)
                    .setTitle(e.title)
                    .setItems(
                        new String[] {"标记已完成", "取消安排"},
                        (d, which) -> {
                          if (controller.busy) return;
                          controller.change(e, which == 0);
                          dialog.dismiss();
                        })
                    .setNegativeButton("返回", null)
                    .show());
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              Event edited;
              try {
                edited = draft.read();
              } catch (IllegalArgumentException ex) {
                error.setText(ex.getMessage());
                return;
              }
              error.setText("正在核对并保存…");
              form.editable(false);
              dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
              dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
              controller.edit(
                  edited,
                  failure -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (failure == null) {
                      if (page == CALENDAR) {
                        day = LocalDate.parse(Time.format(edited.start).substring(0, 10));
                        renderCalendar();
                      }
                      dialog.dismiss();
                      Toast.makeText(this, "日程已修改", Toast.LENGTH_SHORT).show();
                    } else {
                      error.setText(failure);
                      form.editable(true);
                      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                      dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                    }
                  });
            });
    dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
  }

  private void closePanel() {
    ui.attachmentPanel.setVisibility(View.GONE);
  }

  void navigate(int target) {
    page = target;
    closePanel();
    hideKeyboard();
    render();
    if (page != CHAT) controller.refresh();
  }

  void toast(String value) {
    Toast.makeText(this, value, Toast.LENGTH_LONG).show();
  }

  void pick(int which) {
    closePanel();
    try {
      startActivityForResult(ChatAttachment.picker(which), which);
    } catch (ActivityNotFoundException ex) {
      toast("系统文件选择器不可用，可以粘贴文字。");
    }
  }

  private void showPicture() {
    ui.imageTray.setVisibility(controller.picture == null ? View.GONE : View.VISIBLE);
    ui.imagePreview.setImageBitmap(controller.picture == null ? null : controller.picture.image);
  }

  private void recognize(android.net.Uri uri, ChatAttachment.Picture picture) {
    RecognitionDialog.open(
        this,
        uri,
        picture,
        (text, document) -> {
          if (controller.busy || controller.loading) return false;
          String draft = ui.composer.getText().toString();
          String combined = draft.isEmpty() ? text : draft + "\n" + text;
          if (!document && combined.length() > 12000) {
            toast("输入框最多 12000 字，请删减或选择作为资料。");
            return false;
          }
          controller.picture = null;
          showPicture();
          if (document) controller.importText("本机识别文字", text);
          else {
            ui.composer.setText(combined);
            ui.composer.setSelection(combined.length());
            ui.composer.requestFocus();
          }
          return true;
        });
  }

  private void importUri(int which, android.net.Uri uri) {
    if (uri == null) return;
    if (which == ChatAttachment.OCR) {
      recognize(uri, null);
      return;
    }
    if (which != ChatAttachment.IMAGE) {
      navigate(CHAT);
      controller.importFile(uri, which == ChatAttachment.EXCERPT);
      return;
    }
    AlertDialog waiting =
        new AlertDialog.Builder(this).setMessage("正在处理图片…").setCancelable(false).show();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            if (which == ChatAttachment.IMAGE) {
              ChatAttachment.Picture picture = ChatAttachment.read(getApplicationContext(), uri);
              runOnUiThread(
                  () -> {
                    if (isDestroyed() || isFinishing()) return;
                    waiting.dismiss();
                    controller.picture = picture;
                    showPicture();
                  });
            }
          } catch (Exception ex) {
            runOnUiThread(
                () -> {
                  if (isDestroyed() || isFinishing()) return;
                  waiting.dismiss();
                  toast(
                      ex instanceof IllegalArgumentException
                              || ex instanceof java.io.IOException
                                  && ex.getMessage() != null
                                  && ex.getMessage().matches(".*[一-龥].*")
                          ? ex.getMessage()
                          : "读取失败，请重新选择文件。");
                });
          }
        });
  }

  void reviewText(String text) {
    navigate(CHAT);
    controller.importText("粘贴的任务计划", text);
  }

  void planTask() {
    navigate(CHAT);
    controller.promptTask();
    ui.composer.requestFocus();
  }

  void resumeTask(Event e) {
    navigate(CHAT);
    controller.promptRecovery(e);
    ui.composer.requestFocus();
  }

  LinearLayout column() {
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(18), dp(8), dp(18), dp(8));
    return box;
  }

  LinearLayout card(LinearLayout parent) {
    LinearLayout box = column();
    box.setBackground(shape(Color.WHITE, 16));
    box.setPadding(dp(15), dp(13), dp(15), dp(13));
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.topMargin = dp(10);
    parent.addView(box, p);
    return box;
  }

  void tools(int target) {
    startActivity(new Intent(this, ToolsActivity.class).putExtra("page", target));
  }

  private void clearConversation() {
    new AlertDialog.Builder(this)
        .setTitle("清空这段对话？")
        .setMessage("清除聊天、草稿和待发图片，已保存的任务、日程和长期偏好保留。")
        .setNegativeButton("保留", null)
        .setPositiveButton(
            "清空",
            (d, w) -> {
              if (!controller.busy) {
                ui.composer.setText("");
                controller.clear();
              }
            })
        .show();
  }

  private void checkSettings() {
    CheckIns p = controller.checks;
    LinearLayout box = column();
    int pad = dp(20);
    box.setPadding(pad, 0, pad, pad);
    CheckBox enabled = new CheckBox(this), notify = new CheckBox(this);
    enabled.setText("显示今日简报和任务跟进");
    enabled.setChecked(p.enabled);
    notify.setText("任务结束后允许系统通知");
    notify.setChecked(p.notify);
    box.addView(enabled);
    box.addView(notify);
    text(box, "结束 5 分钟后跟进普通室内安排和分日任务。每天最多 3 次通知，至少间隔 1 小时。勿扰时间不影响日程开始提醒。", 14, ink, false);
    EditText start = new EditText(this), end = new EditText(this);
    text(box, "勿扰开始（北京时间）", 14, green, true);
    start.setText(SecretaryProfile.clock(p.quietStart));
    box.addView(start);
    text(box, "勿扰结束", 14, green, true);
    end.setText(SecretaryProfile.clock(p.quietEnd));
    box.addView(end);
    AlertDialog d =
        new AlertDialog.Builder(this)
            .setTitle("简报与任务跟进")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .show();
    d.getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              try {
                int from = SecretaryProfile.minute(start.getText().toString()),
                    to = SecretaryProfile.minute(end.getText().toString());
                if (from == to) throw new IllegalArgumentException("请设置不同的开始和结束时间");
                boolean on = enabled.isChecked(), background = on && notify.isChecked();
                controller.updateChecks(
                    s -> {
                      s.enabled = on;
                      s.notify = background;
                      s.quietStart = from;
                      s.quietEnd = to;
                    });
                d.dismiss();
                if (background
                    && Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED)
                  requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 921);
              } catch (IllegalArgumentException ex) {
                toast(ex.getMessage());
              }
            });
  }

  private void preferences() {
    LinearLayout panel = ui.preferencesContent;
    panel.removeAllViews();
    LinearLayout model = card(panel);
    text(model, "助理与模型", 18, ink, true);
    text(model, "每次外发前在手机上脱敏。仅在发现可能的隐私信息或发送图片时请你核对。请手动补涂人脸、二维码和遗漏的文字。", 14, green, false);
    button(
        model,
        "模型设置",
        () ->
            startActivity(
                new Intent(this, ToolsActivity.class)
                    .putExtra("page", 2)
                    .putExtra("configureModel", true)),
        false);
    button(model, "比赛演示 · 离线体验", () -> ShowcaseDialog.open(this), false);
    button(model, "秘书对我的了解", () -> ProfileDialog.open(this, controller), false);
    button(model, "简报与任务跟进", this::checkSettings, false);
    button(model, "语音输入", this::voiceOptions, false);
    CheckBox silence = new CheckBox(this);
    silence.setText("离线输入说完后自动停录");
    android.content.SharedPreferences voicePrefs = getSharedPreferences("voice", MODE_PRIVATE);
    silence.setChecked(voicePrefs.getBoolean("silence", true));
    silence.setOnCheckedChangeListener(
        (v, on) -> voicePrefs.edit().putBoolean("silence", on).apply());
    model.addView(silence);
    text(model, "录音转成文字后可修改，点发送才会交给秘书。长按秘书回复可核对并朗读。", 13, green, false);
    LinearLayout privacy = card(panel);
    text(privacy, "隐私与个人控制", 18, ink, true);
    text(
        privacy,
        !Reminders.notificationsAllowed(this)
            ? "日程通知未开启或通知渠道已关闭"
            : Reminders.exactAllowed(this)
                ? "日程通知已开启，默认开始前 5 分钟提醒"
                : "默认开始前 5 分钟提醒。精确提醒未开启，通知可能延迟。",
        14,
        green,
        false);
    if (!Reminders.notificationsAllowed(this))
      button(
          privacy,
          "开启日程通知",
          () ->
              startActivity(
                  new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                      .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName())),
          true);
    else if (Build.VERSION.SDK_INT >= 31 && !Reminders.exactAllowed(this))
      button(
          privacy,
          "允许精确提醒",
          () ->
              startActivity(
                  new Intent(
                      android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                      android.net.Uri.parse("package:" + getPackageName()))),
          true);
    button(privacy, "本机隐私词", () -> PrivateTerms.edit(this), false);
    button(privacy, "安全中心", this::security, false);
    button(privacy, "操作日志", this::audit, false);
    button(privacy, "通知、QQ 绑定与数据管理", () -> tools(2), false);
    LinearLayout tools = card(panel);
    text(tools, "更多服务", 18, ink, true);
    button(tools, "多人同行", () -> startActivity(new Intent(this, TripActivity.class)), false);
    button(tools, "QQ 收件", () -> tools(1), false);
    button(tools, "课程与资料", () -> tools(3), false);
    text(panel, "UniPilot  " + BuildConfig.VERSION_NAME, 12, Color.GRAY, false);
  }

  private void security() {
    LinearLayout box = column();
    text(box, "日程、日志和对话在本机加密保存。分日规划在本机计算。", 15, ink, false);
    text(
        box,
        "任务文件在本机提取文字并脱敏，未命中隐私规则时会直接交给模型，补充期间会继续使用附件。确认任务或清空对话后不再携带附件。日程空档在本机核对。",
        14,
        green,
        false);
    if (BuildConfig.DEMO) text(box, "演示包包含预置模型凭据，仅供个人演示。", 13, green, false);
    text(
        box,
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ? "麦克风已授权"
            : "麦克风未授权",
        14,
        ink,
        false);
    button(
        box,
        "管理应用权限",
        () ->
            startActivity(
                new Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName()))),
        false);
    button(box, "清空对话", this::clearConversation, false);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(box);
    new AlertDialog.Builder(this)
        .setTitle("安全中心")
        .setView(scroll)
        .setPositiveButton("返回", null)
        .show();
  }

  private void audit() {
    LinearLayout box = column();
    List<Audit> items = controller.state.audit;
    text(box, items.isEmpty() ? "暂无操作记录" : "仅保存在本机，最多显示最近 100 条。", 14, green, false);
    for (int i = items.size() - 1; i >= 0; i--) {
      Audit log = items.get(i);
      text(box, Time.format(log.at), 12, green, false);
      text(box, log.message, 15, ink, false);
    }
    ScrollView scroll = new ScrollView(this);
    scroll.addView(box);
    new AlertDialog.Builder(this)
        .setTitle("操作日志")
        .setView(scroll)
        .setPositiveButton("返回", null)
        .show();
  }

  private void menu() {
    PopupMenu menu = new PopupMenu(this, ui.more);
    menu.getMenu().add("AI 导入课表");
    menu.getMenu().add("模型与权限");
    menu.getMenu().add("课程与资料");
    menu.getMenu().add("QQ 收件");
    menu.getMenu().add("朗读最新回复");
    menu.getMenu().add("今日简报");
    menu.getMenu().add("今日复盘");
    menu.getMenu().add("近七天复盘");
    menu.getMenu().add("秘书对我的了解");
    menu.getMenu().add("比赛演示");
    menu.getMenu().add("清空对话");
    menu.setOnMenuItemClickListener(
        item -> {
          String title = item.getTitle().toString();
          if (title.equals("AI 导入课表")) {
            startActivity(new Intent(this, TimetableActivity.class));
            return true;
          }
          if (title.equals("比赛演示")) {
            if (controller.busy || controller.loading) toast("等当前操作结束后再开始演示。");
            else ShowcaseDialog.open(this);
            return true;
          }
          if (title.equals("朗读最新回复")) {
            for (int i = controller.memory.messages.size() - 1; i >= 0; i--) {
              Secretary.Message m = controller.memory.messages.get(i);
              if ("assistant".equals(m.role)) {
                reader.preview(m.text, this::voice);
                return true;
              }
            }
            toast("收到回复后，长按消息也能朗读。");
            return true;
          }
          if (title.endsWith("复盘")) {
            if (!controller.busy && !controller.loading)
              controller.localMessage(
                  DayReview.summary(controller.state, Time.now(), title.startsWith("近七天")));
          } else if (title.equals("今日简报")) {
            if (!controller.busy && !controller.loading)
              controller.localMessage(CheckIns.brief(controller.state, Time.now(), false, true));
          } else if (title.equals("秘书对我的了解")) ProfileDialog.open(this, controller);
          else if (title.equals("清空对话")) clearConversation();
          else
            startActivity(
                new Intent(this, ToolsActivity.class)
                    .putExtra("page", title.equals("QQ 收件") ? 1 : title.equals("课程与资料") ? 3 : 2));
          return true;
        });
    menu.show();
  }

  private void voiceOptions() {
    android.content.SharedPreferences prefs = getSharedPreferences("voice", MODE_PRIVATE);
    new AlertDialog.Builder(this)
        .setTitle("语音输入")
        .setSingleChoiceItems(
            new String[] {"Vosk 离线中文 · 本机识别", "系统语音 · 可能联网"},
            prefs.getBoolean("system", false) ? 1 : 0,
            (d, index) -> {
              prefs.edit().putBoolean("system", index == 1).apply();
              d.dismiss();
            })
        .setNegativeButton("返回", null)
        .show();
  }

  private void voice() {
    reader.stop();
    closePanel();
    hideKeyboard();
    if (getSharedPreferences("voice", MODE_PRIVATE).getBoolean("system", false)) {
      systemVoice();
      return;
    }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, VOICE);
      return;
    }
    if (speech != null) speech.cancel();
    speech = new OfflineVoice(this, this::insertVoice, this::systemVoice);
    speech.start();
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(code, permissions, grants);
    if (code == 921) {
      controller.refresh();
      if (grants.length == 0 || grants[0] != PackageManager.PERMISSION_GRANTED)
        toast("通知未开启，请在设置中开启日程通知。");
    }
    if (code == VOICE) {
      if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) voice();
      else toast("麦克风未授权，可在设置的安全中心开启，或继续键盘输入。");
    }
  }

  private void systemVoice() {
    new AlertDialog.Builder(this)
        .setTitle("说给秘书听")
        .setMessage("使用手机系统语音服务，优先请求离线识别。部分设备可能联网。识别后可以修改文字再发送。")
        .setNegativeButton("用键盘", null)
        .setPositiveButton(
            "开始说话",
            (d, w) -> {
              Intent intent =
                  new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                      .putExtra(
                          RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                          RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                      .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                      .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
              try {
                startActivityForResult(intent, VOICE);
              } catch (ActivityNotFoundException ex) {
                Toast.makeText(this, "手机没有可用的语音服务，请用键盘输入。", Toast.LENGTH_LONG).show();
              }
            })
        .show();
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (result == RESULT_OK
        && data != null
        && (request == ChatAttachment.IMAGE
            || request == ChatAttachment.OCR
            || request == ChatAttachment.EXCERPT
            || request == ChatAttachment.FILE
            || request == ChatAttachment.PLAN)) {
      importUri(request, data.getData());
      return;
    }
    if (request == VOICE && result == RESULT_OK && data != null) {
      ArrayList<String> lines = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
      if (lines != null && !lines.isEmpty()) insertVoice(lines.get(0));
    }
  }

  private void insertVoice(String words) {
    if (words == null || words.trim().isEmpty()) return;
    ui.composer.append((ui.composer.length() > 0 ? "，" : "") + words.trim());
    ui.composer.requestFocus();
    ui.composer.setSelection(ui.composer.length());
    toast("已转成文字，核对后再发送。");
  }

  private void hideKeyboard() {
    getSystemService(InputMethodManager.class)
        .hideSoftInputFromWindow(ui.composer.getWindowToken(), 0);
  }
}
