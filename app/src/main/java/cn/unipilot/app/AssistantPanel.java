package cn.unipilot.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Model.Window;
import java.util.*;

final class AssistantPanel {
  static final int SPEAK = 341, FILE = 342, COURSES = 343;

  static final class Conversation {
    StudyAgent agent = new StudyAgent();
    String entry = "", content = "", pendingSource = "本人文字";
    boolean pendingLive = true;
    int version;
  }

  private Conversation chat;
  private EditText composer;
  private final ToolsActivity a;
  private final Repository repo;
  private final Settings settings;

  AssistantPanel(ToolsActivity host, Repository repo, Settings settings, Conversation previous) {
    a = host;
    this.repo = repo;
    this.settings = settings;
    chat = previous == null ? new Conversation() : previous;
  }

  Conversation retained() {
    rememberInput();
    return chat;
  }

  void rememberInput() {
    if (composer != null) {
      chat.entry = a.value(composer);
      composer = null;
    }
  }

  private void redraw() {
    composer = null;
    a.showAssistant();
  }

  private void clear() {
    chat = new Conversation();
    composer = null;
  }

  private void restart(Runnable next) {
    rememberInput();
    if (chat.entry.isEmpty() && chat.content.isEmpty() && chat.agent.title.isEmpty()) {
      clear();
      next.run();
      return;
    }
    new AlertDialog.Builder(a)
        .setTitle("开始新的安排？")
        .setMessage("当前未保存的对话和草稿会清除。")
        .setNegativeButton("继续当前对话", (d, w) -> redraw())
        .setPositiveButton(
            "重新开始",
            (d, w) -> {
              clear();
              next.run();
            })
        .setOnCancelListener(d -> redraw())
        .show();
  }

  private LinearLayout row(LinearLayout parent) {
    LinearLayout r = new LinearLayout(a);
    r.setOrientation(LinearLayout.HORIZONTAL);
    parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
    return r;
  }

  private void action(LinearLayout parent, String label, boolean primary, Runnable fn) {
    Button b = new Button(a);
    b.setText(label);
    b.setTextSize(15);
    b.setAllCaps(false);
    b.setTextColor(primary ? Color.WHITE : Color.rgb(22, 77, 69));
    b.setMinHeight(a.dp(48));
    b.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6));
    GradientDrawable shape = new GradientDrawable();
    shape.setCornerRadius(a.dp(10));
    shape.setColor(primary ? Color.rgb(25, 90, 77) : Color.rgb(232, 243, 237));
    b.setBackground(shape);
    boolean half = parent.getOrientation() == LinearLayout.HORIZONTAL;
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(half ? 0 : -1, -2, half ? 1 : 0);
    lp.topMargin = a.dp(6);
    if (half && parent.getChildCount() > 0) lp.leftMargin = a.dp(8);
    parent.addView(b, lp);
    b.setOnClickListener(
        v -> {
          try {
            fn.run();
          } catch (Exception err) {
            a.error(err);
          }
        });
  }

  private EditText multi(LinearLayout parent, String label, String value) {
    EditText e =
        a.field(
            parent, label, value, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    e.setMinLines(2);
    e.setMaxLines(7);
    e.setSaveEnabled(false);
    return e;
  }

  void draw() {
    StudyAgent d = chat.agent;
    LinearLayout hero = a.card();
    boolean empty = d.title.isEmpty() && chat.content.isEmpty();
    a.text(
        hero,
        empty ? "想安排什么？" : d.kind.label + "  ·  " + (d.title.isEmpty() ? "待核对" : d.title),
        20,
        true);
    if (!empty) {
      if (!d.start.isEmpty()) a.text(hero, d.start + " 开始", 15, false);
      else if (!d.from.isEmpty()) a.text(hero, d.from + " 至 " + d.until, 15, false);
      else if (d.allowRegistered)
        a.text(hero, d.deadline.isEmpty() ? "使用未来七天已登记的空档" : "使用截止前已登记的空档", 14, false);
      if (!d.deadline.isEmpty()) a.text(hero, "截止 " + d.deadline, 14, false);
      if (!d.steps.isEmpty()) a.text(hero, d.steps.replace("\n", "  →  "), 14, false);
      a.text(
          hero,
          (d.duration.isEmpty() ? "时长待定" : d.duration + " 分钟")
              + "  ·  提前 "
              + d.lead
              + " 分钟提醒"
              + (d.outdoor ? "  ·  户外 " + d.city : ""),
          14,
          false);
      if (!d.materials.isEmpty()) a.text(hero, "材料  " + d.materials, 14, false);
      if (!d.place.isEmpty()) a.text(hero, d.place + "  ·  路程 " + d.travel + " 分钟", 14, false);
      if (!d.note.isEmpty()) a.text(hero, d.note, 14, false);
      if (d.model) a.text(hero, "模型建议已填入草稿，请对照原文。", 13, false);
      if (!d.modelNote.isEmpty()) a.text(hero, "模型想确认  " + d.modelNote, 14, false);
    }
    a.text(hero, d.question(a.snapshot()), 16, true);
    if (!chat.content.isEmpty()) {
      TextView history = a.text(hero, "查看已提供的信息", 13, false);
      history.setMinHeight(a.dp(36));
      history.setOnClickListener(
          v ->
              new AlertDialog.Builder(a)
                  .setTitle("本次输入 · " + chat.agent.source)
                  .setMessage(chat.content)
                  .setPositiveButton("返回", null)
                  .show());
    }
    if (d.need(a.snapshot()) == StudyAgent.Need.MILESTONE) {
      for (int i = 0; i < d.milestones.size(); i++) {
        int selected = i;
        action(
            hero,
            d.milestones.get(i),
            false,
            () -> {
              d.selectMilestone(selected, a.snapshot(), Time.now());
              chat.version++;
              redraw();
            });
      }
    }
    if (!empty && d.need(a.snapshot()) == StudyAgent.Need.READY)
      action(hero, d.outdoor ? "查天气并预览" : "预览日程", true, this::plan);
    composer = multi(hero, empty ? "说一句，或输入文字" : "补充或改正上面的信息", chat.entry);
    composer.setHint(empty ? "明天下午复习高数一小时" : "例如，改到明晚七点");
    LinearLayout actions = row(hero);
    action(actions, "语音输入", false, this::voice);
    action(actions, empty ? "开始安排" : "回答助手", true, this::reply);
    if (BuildConfig.DEMO) {
      action(hero, "AI 帮我理解", false, this::cloud);
      a.text(hero, "已预置阿里云模型。发送前可修改片段，确认后再加入日程。", 13, false);
    }
    if (empty && !a.snapshot().availability.isEmpty())
      a.text(hero, "已登记空档。可以直接说“帮我找时间跑步半小时”。", 13, false);
    if (!empty) action(hero, "核对或修改全部信息", false, this::edit);
    LinearLayout files = a.card();
    a.text(files, "学习资料", 17, true);
    a.text(files, "文件在本机读成文字。课表只导入选中的具体课次。", 13, false);
    LinearLayout tools = row(files);
    action(tools, "实验或作业", false, () -> pick(FILE));
    action(tools, "导入课表", false, () -> pick(COURSES));
    action(files, "粘贴课表文字", false, () -> courseText("", "本人粘贴"));
    if (!empty || !chat.entry.isEmpty()) {
      LinearLayout other = a.card();
      a.text(other, "可选的模型辅助", 17, true);
      a.text(other, "每次先核对片段。完整课表和已排任务留在手机。", 13, false);
      action(other, "通过 OpenClaw 手动提取", false, this::handoff);
      action(other, "使用已配置的云模型", false, this::cloud);
      action(other, "重新开始", false, () -> restart(this::redraw));
    }
  }

  void inbox(Inbox item) {
    restart(
        () -> {
          chat.agent.inboxId = item.id;
          chat.agent.source = item.source;
          chat.agent.collected = item.receivedMinute;
          chat.pendingSource = item.source;
          chat.pendingLive = false;
          chat.entry = item.text;
          redraw();
        });
  }

  private void reply() {
    if (composer == null) return;
    String s = a.value(composer);
    if (s.isEmpty()) throw new IllegalArgumentException("请先说一句或输入文字");
    if (chat.content.isEmpty() && chat.agent.replaceId == null)
      chat.agent.source = chat.pendingSource;
    chat.agent.reply(s, chat.pendingLive, a.snapshot(), Time.now());
    chat.content = (chat.content.isEmpty() ? "" : chat.content + "\n") + s;
    if (chat.content.length() > 24000)
      chat.content = chat.content.substring(chat.content.length() - 24000);
    chat.entry = "";
    chat.pendingLive = true;
    chat.pendingSource = "本人文字";
    chat.version++;
    redraw();
  }

  private void voice() {
    new AlertDialog.Builder(a)
        .setTitle("用系统语音识别输入")
        .setMessage("将打开系统语音服务，优先请求离线识别。部分设备仍会联网。转写文字可以修改，确认前不加入日程。")
        .setNegativeButton("用键盘", null)
        .setPositiveButton(
            "开始说话",
            (d, w) -> {
              Intent request =
                  new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                      .putExtra(
                          RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                          RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                      .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                      .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                      .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                      .putExtra(RecognizerIntent.EXTRA_PROMPT, chat.agent.question(a.snapshot()));
              try {
                a.startActivityForResult(request, SPEAK);
              } catch (ActivityNotFoundException | SecurityException ex) {
                a.toast("设备没有可用的语音服务，请用键盘输入");
              }
            })
        .show();
  }

  private void pick(int code) {
    if(code==COURSES){a.startActivity(new Intent(a,TimetableActivity.class).putExtra("pick",true));return;}
    Intent request =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(
                Intent.EXTRA_MIME_TYPES,
                new String[] {
                  "application/pdf",
                  "text/plain",
                  "text/calendar",
                  "application/ics",
                  "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                });
    try {
      a.startActivityForResult(request, code);
    } catch (ActivityNotFoundException ex) {
      a.toast("没有可用的文件选择器，请粘贴文字");
    }
  }

  void result(int request, int code, Intent data) {
    if (code != Activity.RESULT_OK || data == null) return;
    if (request == SPEAK) {
      ArrayList<String> options = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
      if (options == null
          || options.isEmpty()
          || options.get(0) == null
          || options.get(0).trim().isEmpty()) {
        a.toast("没有听清，请再试一次");
        return;
      }
      rememberInput();
      if (chat.entry.isEmpty()) chat.pendingSource = "本人语音";
      chat.entry += (chat.entry.isEmpty() ? "" : "，") + options.get(0).trim();
      chat.version++;
      redraw();
    } else if (request == FILE || request == COURSES) {
      a.work(
          () -> StudyFiles.load(a, data.getData()),
          doc -> {
            if (request == COURSES || doc.source.contains("ICS"))
              courseText(doc.content, doc.source);
            else
              restart(
                  () -> {
                    chat.entry = doc.content.substring(0, Math.min(doc.content.length(), 12000));
                    chat.pendingLive = false;
                    chat.pendingSource = doc.source;
                    chat.agent.source = doc.source;
                    if (doc.content.length() > 12000) a.toast("仅载入前 12000 字，请核对是否包含截止要求");
                    redraw();
                  });
          });
    }
  }

  private void courseText(String source, String kind) {
    LinearLayout panel = a.column();
    a.text(panel, "每行写课程、完整日期和时间范围。ICS 支持有起止时间的单次课程。", 14, false);
    EditText text = multi(panel, "课程内容", source);
    text.setHint("密码学 2027-03-08 08:00-09:40");
    a.form(
        "核对课表原文",
        panel,
        "识别课次",
        dialog -> {
          String raw = a.value(text);
          a.work(
              () -> CourseImport.read(raw, repo.load(), Time.now()),
              parsed -> {
                if (!dialog.isShowing()) return;
                if (parsed.courses.isEmpty())
                  throw new IllegalArgumentException("没有可导入的未来课次。请核对日期、已有冲突和重复规则");
                LinearLayout list = a.column();
                a.text(
                    list,
                    "可导入 "
                        + parsed.courses.size()
                        + " 次，跳过 "
                        + parsed.skipped
                        + " 条过期、冲突或无法解析的记录。选中的课程将锁定时间。",
                    14,
                    false);
                List<CheckBox> rows = new ArrayList<>();
                for (Fixed f : parsed.courses)
                  rows.add(check(list, f.title + "\n" + f.window, true));
                a.form(
                    "选择要锁定的课程",
                    list,
                    "确认导入",
                    confirm -> {
                      Set<Integer> indices = new LinkedHashSet<>();
                      for (int i = 0; i < rows.size(); i++)
                        if (rows.get(i).isChecked()) indices.add(i);
                      a.work(
                          () ->
                              repo.mutate(
                                  parsed.revision(),
                                  s -> parsed.save(s, indices, kind, Time.now())),
                          s -> {
                            confirm.dismiss();
                            dialog.dismiss();
                            a.toast("已锁定 " + indices.size() + " 次课程");
                            a.refresh();
                          });
                    });
              });
        });
  }

  private CheckBox check(LinearLayout box, String title, boolean on) {
    CheckBox b = new CheckBox(a);
    b.setText(title);
    b.setTextSize(15);
    b.setChecked(on);
    box.addView(b);
    return b;
  }

  private void edit() {
    StudyAgent d = chat.agent;
    LinearLayout box = a.column();
    Spinner kind = new Spinner(a);
    String[] labels = new String[IntentModel.Kind.values().length];
    for (IntentModel.Kind k : IntentModel.Kind.values()) labels[k.ordinal()] = k.label;
    kind.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, labels));
    kind.setSelection(d.kind.ordinal());
    box.addView(kind);
    EditText title = a.field(box, "事项", d.title);
    EditText steps = multi(box, "分步安排（每行一步，总时长平均分配）", d.steps);
    EditText duration = a.field(box, "总时长（分钟）", d.duration, InputType.TYPE_CLASS_NUMBER);
    EditText deadline = a.field(box, "截止时间（可留空）", d.deadline);
    a.text(box, "时间使用北京时间，例如 2027-01-06 18:00。固定开始和可用时段选一种。", 14, false);
    EditText start = a.field(box, "固定开始", d.start);
    EditText from = a.field(box, "最早可用", d.from);
    EditText until = a.field(box, "最晚结束", d.until);
    CheckBox registered = check(box, "使用已登记的可补排时段（无截止时查看未来七天）", d.allowRegistered);
    EditText place = a.field(box, "地点（可留空）", d.place);
    EditText travel = a.field(box, "路程（分钟）", String.valueOf(d.travel), InputType.TYPE_CLASS_NUMBER);
    EditText lead =
        a.field(box, "出发或开始前提醒（分钟）", String.valueOf(d.lead), InputType.TYPE_CLASS_NUMBER);
    CheckBox rain = check(box, "户外活动，避开降水和恶劣天气", d.outdoor);
    EditText city = a.field(box, "预报城市（仅户外需要）", d.city);
    a.form(
        "修改安排",
        box,
        "更新草稿",
        dialog -> {
          int l = a.integer(lead), t = a.integer(travel);
          if (l < 1 || l > 180 || t < 0 || t > 360)
            throw new IllegalArgumentException("提前 1 至 180 分钟，路程为 0 至 360 分钟");
          if (!a.value(start).isEmpty()
              && (!a.value(from).isEmpty() || !a.value(until).isEmpty() || registered.isChecked()))
            throw new IllegalArgumentException("固定时间请清空灵活范围并取消勾选已登记时段");
          if ((!a.value(from).isEmpty() || !a.value(until).isEmpty()) && registered.isChecked())
            throw new IllegalArgumentException("本次可用时段和已登记时段请选择一种");
          for (EditText date : new EditText[] {start, from, until, deadline})
            if (!a.value(date).isEmpty()) Time.parse(a.value(date));
          if (StudyAgent.dependsOnWeather(a.value(title)) && !rain.isChecked())
            throw new IllegalArgumentException("户外跑步需要查看天气。如在室内，请在事项中注明室内或跑步机");
          d.kind = IntentModel.Kind.values()[kind.getSelectedItemPosition()];
          d.title = a.value(title);
          d.steps = a.value(steps);
          d.duration = a.value(duration);
          d.start = a.value(start);
          d.from = a.value(from);
          d.until = a.value(until);
          d.allowRegistered = registered.isChecked();
          d.deadline = a.value(deadline);
          d.assignment = !d.deadline.isEmpty() || !d.steps.isEmpty();
          d.place = a.value(place);
          d.travel = t;
          d.lead = l;
          d.outdoor = rain.isChecked();
          d.city = a.value(city);
          d.note = "";
          d.modelNote = "";
          chat.version++;
          dialog.dismiss();
          redraw();
        });
  }

  private void plan() {
    if (composer != null && !a.value(composer).isEmpty())
      throw new IllegalArgumentException("请先提交或清除输入框中的补充内容");
    StudyPlanner.Request r = chat.agent.asRequest(a.snapshot());
    int revision = chat.version;
    Conversation active = chat;
    if (!r.outdoor) {
      if (chat.agent.kind == IntentModel.Kind.SOCIAL && r.fixedStart == 0) {
        List<Window> choices = SocialAgent.alternatives(a.snapshot(), r, Time.now());
        if (choices.size() > 1) {
          String[] labels = new String[choices.size()];
          for (int i = 0; i < choices.size(); i++) labels[i] = choices.get(i).toString();
          new AlertDialog.Builder(a)
              .setTitle("选择本人方便的时段")
              .setItems(
                  labels,
                  (dialog, index) -> {
                    r.fixedStart = choices.get(index).start;
                    r.window = null;
                    r.useRegistered = false;
                    preview(r, null, active, revision);
                  })
              .setNegativeButton("返回", null)
              .show();
          return;
        }
      }
      preview(r, null, active, revision);
      return;
    }
    LinearLayout box = a.column();
    a.text(box, "先把城市名发送给 Open-Meteo 地名服务，再选择城市中心坐标查询 8 天逐小时天气。课程和具体日程留在本机。", 14, false);
    EditText name = a.field(box, "城市", r.city);
    CheckBox recheck = check(box, "提醒时再查一次天气，使用同一城市坐标", false);
    a.text(box, "避开降水、雾、雷暴及降水概率达到 50% 的时段。预报会变化。", 14, false);
    a.form(
        "核对天气查询",
        box,
        "查找城市",
        dialog -> {
          String city = a.value(name);
          boolean refresh = recheck.isChecked();
          a.work(
              () -> WeatherClient.cities(city),
              choices -> {
                if (!dialog.isShowing() || active != chat || revision != chat.version) return;
                String[] names = new String[choices.size()];
                for (int i = 0; i < choices.size(); i++) names[i] = choices.get(i).toString();
                new AlertDialog.Builder(a)
                    .setTitle("选择预报地点")
                    .setNegativeButton("返回", null)
                    .setItems(
                        names,
                        (d, index) -> {
                          WeatherClient.City pick = choices.get(index);
                          r.city = pick.name;
                          r.refreshWeather = refresh;
                          a.work(
                              () -> WeatherClient.query(pick, false),
                              forecast -> {
                                if (!dialog.isShowing()
                                    || active != chat
                                    || revision != chat.version) return;
                                dialog.dismiss();
                                preview(r, forecast, active, revision);
                              });
                        })
                    .show();
              });
        });
  }

  private void preview(
      StudyPlanner.Request request, RainForecast forecast, Conversation active, int revision) {
    a.work(
        () -> StudyPlanner.preview(repo.load(), request, forecast, Time.now()),
        p -> {
          if (active != chat
              || revision != chat.version
              || composer == null
              || !a.value(composer).isEmpty()) {
            a.toast("草稿已变化，请重新预览");
            return;
          }
          String status = Reminders.notificationsAllowed(a) ? "" : "\n\n通知权限或渠道尚未开启，授权后才能收到提醒。";
          boolean approximate =
              Build.VERSION.SDK_INT >= 31
                  && !a.getSystemService(android.app.AlarmManager.class).canScheduleExactAlarms();
          if (approximate) status += "\n当前系统提醒可能延迟，可在设置中允许精确提醒。";
          new AlertDialog.Builder(a)
              .setTitle("确认加入日程")
              .setMessage(p.describe() + status)
              .setNegativeButton("继续修改", null)
              .setPositiveButton(
                  "确认并设置提醒",
                  (dialog, which) -> {
                    if (active != chat
                        || revision != chat.version
                        || composer == null
                        || !a.value(composer).isEmpty()) {
                      a.toast("内容已变化，请重新预览");
                      return;
                    }
                    a.work(
                        () -> {
                          repo.commitStudy(p);
                          try {
                            Reminders.reconcile(a, false);
                            return true;
                          } catch (Exception ex) {
                            return false;
                          }
                        },
                        ok -> {
                          if (active == chat) clear();
                          a.toast(ok ? "已保存，可在今日查看提醒状态" : "日程已保存，请到设置重试提醒");
                          a.studySaved();
                        });
                  })
              .show();
        });
  }

  private String source() {
    String awaiting = composer == null ? chat.entry : a.value(composer);
    return (chat.content + (awaiting.isEmpty() ? "" : "\n" + awaiting)).trim();
  }

  private void applyModel(String response, String approved) {
    String raw = response.trim().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
    StudyAgent target = chat.agent;
    if (chat.content.isEmpty() && target.title.isEmpty()) {
      target = new StudyAgent();
      target.source = chat.pendingSource;
      target.inboxId = chat.agent.inboxId;
      target.collected = chat.agent.collected;
      target.reply(approved, chat.pendingLive, a.snapshot(), Time.now());
    }
    try {
      StudyProposal.apply(target, raw, approved);
    } catch (RuntimeException ex) {
      throw new IllegalArgumentException("建议缺少原文依据或格式不正确，请继续本机核对");
    }
    chat.agent = target;
    if (chat.content.isEmpty()) {
      chat.content = approved;
      chat.agent.source = chat.pendingSource;
      chat.agent.collected = Time.now();
      chat.entry = "";
      chat.pendingLive = true;
    } else if (composer != null && !a.value(composer).isEmpty()) {
      chat.entry = a.value(composer);
    }
    chat.version++;
    redraw();
  }

  private void cloud() {
    String input = source();
    if (input.isEmpty()) throw new IllegalArgumentException("请先输入要安排的事情，再点击 AI 帮我理解");
    Conversation current = chat;
    a.work(
        () -> settings.model(),
        config -> {
          if (current != chat || composer == null || !source().equals(input)) return;
          if (config.endpoint.isEmpty() || config.key.isEmpty() || config.model.isEmpty()) {
            a.configureModel();
            return;
          }
          LinearLayout box = a.column();
          a.text(
              box,
              "接收方 " + StudyCloud.endpoint(config.endpoint) + "\n模型 " + config.model,
              14,
              true);
          EditText selected = multi(box, "请删去身份信息，只发送必要片段", PrivacyFilter.mask(input));
          a.form(
              "本次授权",
              box,
              "发送这段文字",
              dialog -> {
                String text = a.value(selected);
                Conversation active = chat;
                int version = chat.version;
                if (text.isEmpty() || text.length() > 12000)
                  throw new IllegalArgumentException("请保留 1 至 12000 字");
                a.work(
                    () -> StudyCloud.ask(config, text),
                    raw -> {
                      if (!dialog.isShowing()
                          || active != chat
                          || chat.version != version
                          || !text.equals(a.value(selected))) return;
                      applyModel(raw, PrivacyFilter.mask(text));
                      dialog.dismiss();
                    });
              });
        });
  }

  private void handoff() {
    LinearLayout panel = a.column();
    a.text(panel, "在你配置好 Token Plan 的 OpenClaw 中手动提问。请先删掉个人信息，复制后剪贴板会包含所选文字。", 14, false);
    EditText selected = multi(panel, "仅提供这一段", PrivacyFilter.mask(source()));
    action(
        panel,
        "复制问题和所选片段",
        false,
        () -> {
          String text = a.value(selected);
          String prompt =
              StudyCloud.body("external", text)
                  .getAsJsonArray("messages")
                  .get(0)
                  .getAsJsonObject()
                  .get("content")
                  .getAsString();
          a.work(
              () -> PrivateTerms.hide(PrivacyFilter.mask(text), settings.get(PrivateTerms.KEY)),
              safe -> {
                if (!text.equals(a.value(selected)) || !selected.isAttachedToWindow()) return;
                ClipData clip = ClipData.newPlainText("学习安排", prompt + "\n\n资料\n" + safe);
                if (Build.VERSION.SDK_INT >= 33) {
                  android.os.PersistableBundle options = new android.os.PersistableBundle();
                  options.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                  clip.getDescription().setExtras(options);
                }
                a.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
                a.toast("已复制，请将工具返回的 JSON 粘贴到下方");
              });
        });
    EditText response = multi(panel, "粘贴 JSON 结果", "");
    a.form(
        "用 OpenClaw 协助提取",
        panel,
        "核对并填入草稿",
        dialog -> {
          applyModel(a.value(response), a.value(selected));
          dialog.dismiss();
        });
  }

  void context(LinearLayout card, Event e) {
    Origin o = e.origin;
    if (o.total > 1) {
      int count = 0;
      for (Event other : a.snapshot().events)
        if (other.origin != null && Objects.equals(other.origin.group, o.group) && other.done)
          count++;
      a.text(card, "第 " + o.order + " 步，共 " + o.total + " 步  ·  已完成 " + count + " 步", 14, true);
    }
    if (o.deadline > 0) a.text(card, "截止 " + Time.format(o.deadline), 14, false);
    if (o.weather)
      a.text(card, o.summary + (o.refreshWeather ? "\n提醒时复查天气" : "\n出发前请核对天气"), 13, false);
    if (e.active()) {
      if (!e.location.isEmpty()) a.button(card, "在地图中查看地点", () -> map(e.location));
      a.text(card, "计划提醒 " + Time.format(e.reminderAt()), 15, true);
      LinearLayout controls = row(card);
      action(controls, "已完成", false, () -> finish(e, true));
      action(controls, "取消本项", false, () -> finish(e, false));
      if (e.end > Time.now() && o.total == 1)
        action(card, o.weather ? "复查天气或改期" : "调整时间", false, () -> revise(e));
    }
    a.text(
        card, o.agent + "  ·  " + o.source + "  ·  " + Time.format(o.confirmed) + " 确认", 12, false);
  }

  private void map(String location) {
    new AlertDialog.Builder(a)
        .setTitle("用地图搜索地点？")
        .setMessage("将把下方地点交给你选择的地图应用。\n" + location)
        .setNegativeButton("返回", null)
        .setPositiveButton(
            "打开地图",
            (d, w) -> {
              Intent intent =
                  new Intent(
                      Intent.ACTION_VIEW,
                      android.net.Uri.parse("geo:0,0?q=" + android.net.Uri.encode(location)));
              try {
                a.startActivity(intent);
              } catch (ActivityNotFoundException ex) {
                a.toast("未安装支持地点搜索的地图应用");
              }
            })
        .show();
  }

  private void finish(Event e, boolean done) {
    long expected = a.snapshot().revision;
    new AlertDialog.Builder(a)
        .setTitle(done ? "确认完成这一项？" : "取消这一项？")
        .setMessage(e.title + "\n撤销本项后续提醒，保留其他安排。")
        .setNegativeButton("返回", null)
        .setPositiveButton(
            "确定",
            (d, w) ->
                a.work(
                    () -> {
                      repo.mutate(
                          expected,
                          state -> {
                            if (done) StudyPlanner.finish(state, e.id, e.version, Time.now());
                            else {
                              Event current = state.event(e.id);
                              if (current == null
                                  || !current.active()
                                  || current.version != e.version)
                                throw new IllegalArgumentException("事项已变化");
                              current.cancelled = true;
                              current.version++;
                              state.log("取消「" + e.title + "」", Time.now());
                            }
                          });
                      Reminders.reconcile(a, false);
                      return true;
                    },
                    v -> a.refresh()))
        .show();
  }

  private void revise(Event e) {
    restart(
        () -> {
          Origin o = e.origin;
          StudyAgent d = chat.agent;
          d.day = java.time.LocalDate.parse(Time.format(e.start).substring(0, 10));
          d.replaceId = e.id;
          d.title = e.title;
          d.place = e.location;
          d.city = o.city == null ? "" : o.city.substring(o.city.lastIndexOf(" ") + 1);
          d.source = "本人改期";
          d.duration = String.valueOf(e.end - e.start);
          d.lead = o.lead;
          d.travel = e.travelMinutes;
          d.start = Time.format(e.start);
          d.outdoor = o.weather;
          d.deadline = o.deadline > 0 ? Time.format(o.deadline) : "";
          for (IntentModel.Kind k : IntentModel.Kind.values())
            if (k.label.equals(o.agent)) d.kind = k;
          d.note = "可直接说新时间。需要另选空档时，请填写可用范围。";
          redraw();
        });
  }

  void course(LinearLayout card, Fixed f) {
    a.text(
        card,
        f.title
            + "\n"
            + f.window
            + (f.source == null ? "" : "\n" + f.source + " · " + Time.format(f.confirmed) + " 确认"),
        14,
        false);
    int i = a.snapshot().fixed.indexOf(f);
    long rev = a.snapshot().revision;
    a.button(
        card,
        "移除这次锁定",
        () ->
            new AlertDialog.Builder(a)
                .setTitle("移除这一次课程或锁定时段？")
                .setMessage(f.title + "\n" + f.window)
                .setNegativeButton("保留", null)
                .setPositiveButton(
                    "移除",
                    (d, w) ->
                        a.work(() -> repo.mutate(rev, s -> s.fixed.remove(i)), s -> a.refresh()))
                .show());
  }
}
