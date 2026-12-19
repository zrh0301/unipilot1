package cn.unipilot.app;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import cn.unipilot.app.TripClient.Room;
import cn.unipilot.core.*;
import cn.unipilot.core.TripPlan.Profile;
import com.google.gson.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** One private trip at a time. No background polling, and no automatic vote or calendar write. */
public final class TripActivity extends Activity {
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Runnable poll = () -> refresh(true);
  private final int green = Color.rgb(30, 94, 73), ink = Color.rgb(22, 60, 47);
  private LinearLayout body;
  private ScrollView scroll;
  private TextView status;
  private Settings settings;
  private Repository repo;
  private TripClient client;
  private Room room;
  private boolean watching, active, busy;
  private int generation;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    settings = new Settings(this);
    repo = Repository.get(this);
    LinearLayout root = column();
    setContentView(root);
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets b =
                insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(dp(18), b.top, dp(18), b.bottom);
          } else
            v.setPadding(
                dp(18),
                insets.getSystemWindowInsetTop(),
                dp(18),
                insets.getSystemWindowInsetBottom());
          return insets;
        });
    button(root, "‹  返回助理", false, this::finish);
    text(root, "一起出发", 24);
    status = text(root, "", 14);
    scroll = new ScrollView(this);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    body = column();
    scroll.addView(body);
    work(
        () -> TripClient.restore(settings),
        saved -> {
          client = saved;
          if (client == null) welcome();
          else reconnect();
        });
  }

  @Override
  protected void onResume() {
    super.onResume();
    active = true;
    if (watching && !busy) refresh(true);
  }

  @Override
  protected void onPause() {
    active = false;
    handler.removeCallbacks(poll);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    generation++;
    handler.removeCallbacks(poll);
    super.onDestroy();
  }

  private void schedule() {
    handler.removeCallbacks(poll);
    if (watching && active) handler.postDelayed(poll, 8000);
  }

  private void page(String title) {
    watching = false;
    handler.removeCallbacks(poll);
    body.removeAllViews();
    scroll.scrollTo(0, 0);
    status.setText(title);
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private LinearLayout column() {
    LinearLayout b = new LinearLayout(this);
    b.setOrientation(LinearLayout.VERTICAL);
    return b;
  }

  private GradientDrawable shape(int color) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(15));
    return d;
  }

  private LinearLayout card(String title) {
    LinearLayout box = column();
    box.setBackground(shape(Color.WHITE));
    box.setPadding(dp(16), dp(10), dp(16), dp(14));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(0, dp(6), 0, dp(8));
    body.addView(box, lp);
    text(box, title, 18);
    return box;
  }

  private TextView text(LinearLayout box, String value, int size) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(size >= 17 ? ink : green);
    if (size >= 17) t.setTypeface(null, android.graphics.Typeface.BOLD);
    t.setPadding(0, dp(5), 0, dp(6));
    box.addView(t);
    return t;
  }

  private EditText field(LinearLayout box, String label, String value, boolean numeric) {
    text(box, label, 14);
    EditText e = new EditText(this);
    e.setContentDescription(label);
    e.setTextSize(16);
    e.setSingleLine(true);
    e.setSaveEnabled(false);
    e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    e.setInputType(
        numeric
            ? InputType.TYPE_CLASS_NUMBER
            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    e.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    e.setText(value);
    box.addView(e);
    return e;
  }

  private Spinner options(LinearLayout box, String label, String... answers) {
    text(box, label, 14);
    Spinner spinner = new Spinner(this);
    spinner.setContentDescription(label);
    spinner.setAdapter(
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, answers));
    box.addView(spinner, -1, dp(48));
    return spinner;
  }

  private void button(LinearLayout box, String label, boolean primary, Runnable action) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(15);
    b.setTextColor(primary ? Color.WHITE : green);
    b.setBackground(shape(primary ? green : Color.rgb(230, 241, 233)));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.topMargin = dp(6);
    box.addView(b, lp);
    b.setOnClickListener(v -> run(action));
  }

  private void run(Runnable action) {
    if (busy) {
      Toast.makeText(this, "正在同步，请稍候", Toast.LENGTH_SHORT).show();
      return;
    }
    try {
      action.run();
    } catch (RuntimeException e) {
      error(e);
    }
  }

  private void confirm(String title, String detail, String label, Runnable yes) {
    AlertDialog d =
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(detail)
            .setPositiveButton(label, (dialog, i) -> run(yes))
            .setNegativeButton("返回", null)
            .create();
    d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    d.show();
  }

  private void error(Exception e) {
    String msg = "无法连接同行服务，请检查地址或网络后刷新";
    if (e instanceof Network.HttpFailure) {
      int code = ((Network.HttpFailure) e).status;
      msg =
          code == 409
              ? "房间已更新、已满或已定案，请刷新后核对"
              : code == 403 || code == 404 || code == 410
                  ? "邀请无效、房间已关闭或成员已退出"
                  : "服务未接受操作（" + code + "）";
    } else if (e instanceof UploadReview.Cancelled) msg = e.getMessage();
    else if (e instanceof DateTimeException) msg = "日期请填 yyyy-MM-dd，时间请填 HH:mm";
    else if (e instanceof java.security.GeneralSecurityException) msg = "未通过加密校验，已停止处理";
    else if (e instanceof JsonParseException) msg = "回复格式有误，请直接手动选择";
    else if (e instanceof NumberFormatException) msg = "请填完费用和时间等数字选项";
    else if (e instanceof IllegalArgumentException || e instanceof IllegalStateException)
      msg =
          e.getMessage() != null && e.getMessage().matches("^[一-龥].*")
              ? e.getMessage()
              : "请核对输入或直接手动选择";
    status.setText(msg);
    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
  }

  private <T> void work(Callable<T> job, Consumer<T> next) {
    busy = true;
    int ticket = ++generation;
    handler.removeCallbacks(poll);
    UniPilotApp.WORK.execute(
        () -> {
          try {
            T result = job.call();
            handler.post(
                () -> {
                  if (ticket != generation || isFinishing()) return;
                  busy = false;
                  try {
                    next.accept(result);
                  } catch (RuntimeException e) {
                    error(e);
                  }
                  schedule();
                });
          } catch (Exception ex) {
            handler.post(
                () -> {
                  if (ticket != generation || isFinishing()) return;
                  busy = false;
                  if (room == null && ex instanceof IllegalArgumentException) client = null;
                  if (client != null
                      && (room == null
                          || ex instanceof Network.HttpFailure
                              && (((Network.HttpFailure) ex).status == 403
                                  || ((Network.HttpFailure) ex).status == 404
                                  || ((Network.HttpFailure) ex).status == 410))) recoveryPage();
                  error(ex);
                  schedule();
                });
          }
        });
  }

  private void refresh(boolean automatic) {
    if (busy || client == null || automatic && (!active || !watching)) return;
    work(
        client::read,
        r -> {
          if (!automatic || room == null || r.changed(room)) showRoom(r);
          else status.setText(progress(r));
        });
  }

  private void recoveryPage() {
    page("恢复上次连接");
    LinearLayout box = card("尚未同步");
    text(box, client.host() + "\n未能读取房间时可以稍后重试。清除本机凭据后无法恢复原身份。", 14);
    button(box, "重新连接", true, () -> refresh(false));
    button(
        box,
        "清除本机凭据",
        false,
        () ->
            confirm(
                "忘记这个房间？",
                "不能退出远端房间或恢复该身份。",
                "仅清除本机",
                () ->
                    work(
                        () -> {
                          client.forget();
                          return true;
                        },
                        ok -> welcome())));
  }

  private void reconnect() {
    recoveryPage();
    refresh(false);
  }

  private void welcome() {
    room = null;
    client = null;
    page("2–4 人 · 同城半日 · 北京时间");
    LinearLayout box = card("和朋友找一个共同空档");
    text(box, "每位成员单独回答助理。不会向同行服务发送日程、预算上限和返程要求。请使用可信的同行服务。", 15);
    EditText url =
        field(box, "服务地址（含 https://）", BuildConfig.DEBUG ? "http://127.0.0.1:8790" : "", false);
    Spinner count = options(box, "共几人参加？", "2 人", "3 人", "4 人");
    button(
        box,
        "发起出行",
        true,
        () -> {
          TripClient c = TripClient.setup(settings, value(url), null);
          edit(c, count.getSelectedItemPosition() + 2, null);
        });
    LinearLayout join = card("收到邀请？");
    EditText code = field(join, "粘贴 UP1 邀请口令", "", false);
    button(
        join,
        "加入出行",
        true,
        () -> {
          TripClient c = TripClient.setup(settings, value(url), value(code));
          client = c;
          work(c::join, this::showRoom);
        });
    text(join, "请与发起人使用同一服务，口令仅发给同行人。一次保留一个房间，创建七天后过期。", 13);
  }

  private static String value(EditText e) {
    return e.getText().toString().trim();
  }

  private static int number(EditText e) {
    return Integer.parseInt(value(e));
  }

  private static int minute(EditText e) {
    LocalTime time = LocalTime.parse(value(e));
    if (!value(e).matches("[0-9]{2}:[0-9]{2}")) throw new IllegalArgumentException("时间请填 HH:mm");
    return time.getHour() * 60 + time.getMinute();
  }

  private static String clock(int minutes) {
    return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
  }

  private void edit(TripClient c, int count, Room before) {
    TripPlan old = before == null ? null : before.plan;
    page("共同提议 · 只填写可与每位成员分享的内容");
    LinearLayout box = card("哪天出发？");
    EditText date =
        field(
            box,
            "日期 yyyy-MM-dd",
            old == null ? Time.today().plusDays(1).toString() : old.date,
            false);
    EditText first = field(box, "最早集合 HH:mm", old == null ? "13:30" : clock(old.first), false);
    EditText last = field(box, "最晚集合 · 每半小时一个候选", old == null ? "15:00" : clock(old.last), false);
    EditText duration = field(box, "游玩时长（分钟）", old == null ? "120" : "" + old.duration, true);
    LinearLayout venues = card("去哪里？");
    text(venues, "填 1–3 个公共场馆和预计人均总费用。请自行核对开放时间及票价，不要填写住址。", 14);
    EditText[] names = new EditText[3], costs = new EditText[3];
    for (int i = 0; i < 3; i++) {
      boolean exists = old != null && i < old.places.length;
      names[i] = field(venues, "地点 " + (i + 1), exists ? old.places[i] : "", false);
      costs[i] = field(venues, "人均费用 " + (i + 1) + "（元）", exists ? "" + old.costs[i] : "", true);
    }
    button(
        body,
        old == null ? "核对并创建" : "核对新提议",
        true,
        () -> {
          TripPlan p = new TripPlan();
          p.date = value(date);
          p.first = minute(first);
          p.last = minute(last);
          p.duration = number(duration);
          if (LocalDate.parse(p.date).isBefore(Time.today()))
            throw new IllegalArgumentException("不能发起过去的出行");
          List<String> places = new ArrayList<>();
          List<Integer> fees = new ArrayList<>();
          for (int i = 0; i < 3; i++)
            if (!value(names[i]).isEmpty() || !value(costs[i]).isEmpty()) {
              places.add(value(names[i]));
              fees.add(number(costs[i]));
            }
          p.places = places.toArray(new String[0]);
          p.costs = fees.stream().mapToInt(x -> x).toArray();
          p.validate();
          confirm(
              "以下提议会加密分享给同行人",
              summary(p) + (old == null ? "" : "\n会清空本轮所有评价和确认。"),
              "发布提议",
              () -> {
                client = c;
                work(() -> c.createOrRevise(p, count, before), this::showRoom);
              });
        });
    button(
        body,
        "返回",
        false,
        () -> {
          if (before == null) welcome();
          else showRoom(before);
        });
  }

  private String summary(TripPlan p) {
    StringBuilder b =
        new StringBuilder(
            p.date
                + " · "
                + clock(p.first)
                + " 至 "
                + clock(p.last)
                + " 集合\n每 30 分钟一档 · 游玩 "
                + p.duration
                + " 分钟");
    for (int i = 0; i < p.places.length; i++)
      b.append("\n")
          .append(i + 1)
          .append("  ")
          .append(p.places[i])
          .append(" · 约 ")
          .append(p.costs[i])
          .append(" 元");
    return b.toString();
  }

  private String progress(Room r) {
    return "第 "
        + r.planVersion
        + " 版  ·  "
        + r.joined
        + "/"
        + r.total
        + " 已加入  ·  "
        + r.replies
        + " 已答复  ·  "
        + r.agreements
        + " 已确认";
  }

  private void showRoom(Room r) {
    room = r;
    page(progress(r));
    watching = true;
    LinearLayout info = card(r.done() ? "全员已定案" : "共同提议");
    text(info, summary(r.plan), 15);
    if (!r.done() && r.owner && r.joined < r.total)
      button(
          info,
          "复制邀请口令",
          false,
          () -> {
            ClipData clip = ClipData.newPlainText("同行邀请", client.code());
            if (Build.VERSION.SDK_INT >= 33) {
              PersistableBundle extras = new PersistableBundle();
              extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
              clip.getDescription().setExtras(extras);
            }
            getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            Toast.makeText(this, "已复制，口令含房间密钥。请私发给同行人，并单独告知服务地址。", Toast.LENGTH_LONG).show();
          });
    Profile profile = client.profile(r);
    if (r.done()) {
      LinearLayout agreed = card("已确定 · " + r.savedCount + "/" + r.total + " 已保存");
      text(agreed, r.plan.description(r.choice), 17);
      if (profile != null) text(agreed, personal(r, profile, r.choice), 15);
      if (!r.saved && profile != null)
        button(
            agreed,
            "保存到我的日程并设置提醒",
            true,
            () -> work(() -> client.save(r, getApplicationContext()), this::showRoom));
      else text(agreed, r.saved ? "本机已保存，请检查通知权限。" : "缺少本机答复，请按上方方案手动核对。", 14);
    } else {
      if (!r.agreed) button(info, r.mine == null ? "和我的助理商量" : "修改我的答复", true, () -> questions(r));
      if (r.replies < r.total) text(info, "等大家都回答后，助理会筛选共同空档。未答复不会视为同意。", 14);
      else if (r.ranked.length == 0) {
        LinearLayout no = card("本轮没有全员可行的方案");
        text(no, "想换个日期、地点，还是缩短游玩时间？不会自动放宽个人限制。", 15);
        if (r.plan.duration >= 45)
          button(
              no,
              "提议缩短 30 分钟",
              true,
              () -> {
                TripPlan p = new Gson().fromJson(new Gson().toJson(r.plan), TripPlan.class);
                p.duration -= 30;
                confirm(
                    "重新征求所有人意见",
                    summary(p) + "\n旧评价全部失效。",
                    "发起新一轮",
                    () -> work(() -> client.createOrRevise(p, r.total, r), this::showRoom));
              });
      } else {
        LinearLayout choices = card(r.choice < 0 ? "全员可行 · 按首选票数排序" : "等待同意同一方案");
        int shown = 0;
        for (int index : r.ranked) {
          if (r.choice >= 0 && r.choice != index) continue;
          text(choices, r.plan.description(index), 17);
          if (profile != null) text(choices, personal(r, profile, index), 14);
          if (!r.agreed)
            button(
                choices,
                "同意方案 " + (shown + 1),
                shown == 0,
                () ->
                    confirm(
                        "确认这份行程？",
                        r.plan.description(index) + "\n全员同意后定案，再由各自手机保存。",
                        "同意",
                        () -> work(() -> client.agree(r, index, repo.load()), this::showRoom)));
          if (++shown == 3) break;
        }
        if (r.agreed)
          button(choices, "撤回我的同意", false, () -> work(() -> client.withdraw(r), this::showRoom));
      }
      button(body, "建议改时间或地点", false, () -> edit(client, r.total, r));
    }
    button(body, "刷新进度", false, () -> refresh(false));
    text(body, client.host() + " · 前台每 8 秒同步\n房间有效至 " + Time.format(r.expires / 60000), 13);
    String leave = r.done() ? "结束本机查看" : r.owner ? "关闭房间" : "退出房间";
    button(
        body,
        leave,
        false,
        () ->
            confirm(
                leave + "？",
                r.done() ? "清除本机成员凭据，不影响已保存日程。" : r.owner ? "其他成员也将无法继续。" : "其他成员需要重新评价。",
                leave,
                () ->
                    work(
                        () -> {
                          client.leave(r);
                          return true;
                        },
                        ok -> welcome())));
    schedule();
  }

  private String personal(Room r, Profile p, int index) {
    var e = r.plan.reservation("", index, p);
    return "我 · " + Time.clock(e.departure()) + " 出门，预计 " + Time.clock(e.end) + " 返回";
  }

  private void questions(Room r) {
    page("本机问答 · 只向房间提交候选评价");
    Profile old = client.profile(r);
    TripPlan p = r.plan;
    LinearLayout intro = card("这次有什么要求？");
    text(intro, summary(p) + "\n可以直接选答。若使用模型，会发送下方脱敏后的个人描述，候选场馆名用编号代替。描述中提到的预算和时间也会发送。", 14);
    EditText sentence = field(intro, "可选 · 例如最晚 17:00 回家，预算 80 元，首选地点 1", "", false);
    LinearLayout limit = card("你当天什么时候方便？");
    text(limit, "助理会再核对本机课表、任务、用餐和通勤。未记录的约束请自己补充。", 14);
    EditText earliest = field(limit, "最早出门 HH:mm", old == null ? "" : clock(old.earliest), false);
    quick(limit, earliest, "08:00", "13:00", "14:00");
    EditText latest = field(limit, "最晚返回 HH:mm", old == null ? "" : clock(old.latest), false);
    quick(limit, latest, "16:00", "16:30", "17:00", "18:00");
    EditText budget = field(limit, "最多愿意花多少元？", old == null ? "" : "" + old.budget, true);
    quick(limit, budget, "50", "80", "100", "200");
    EditText[] travel = new EditText[p.places.length];
    Spinner[] rating = new Spinner[p.places.length];
    for (int i = 0; i < travel.length; i++) {
      LinearLayout place = card((i + 1) + " · " + p.places[i] + "   约 " + p.costs[i] + " 元");
      rating[i] = options(place, "你想去吗？", "暂未决定", "不去", "可以", "首选");
      if (old != null) rating[i].setSelection(old.rating[i] + 1);
      travel[i] = field(place, "单程分钟 · 往返按较长的一程预留", old == null ? "" : "" + old.travel[i], true);
      quick(place, travel[i], "10", "20", "30", "45");
    }
    button(
        intro,
        "让模型帮我填写",
        false,
        () -> {
          String input = value(sentence);
          work(
              () -> TripAdvisor.suggest(settings.model(), p, input),
              data -> {
                if (!input.equals(value(sentence))) return;
                fill(earliest, data, "earliest", true);
                fill(latest, data, "latest", true);
                fill(budget, data, "budget", false);
                for (int i = 0; i < travel.length; i++) {
                  fill(travel[i], data, "travel" + (i + 1), false);
                  JsonElement v = data.get("rating" + (i + 1));
                  if (v != null && v.isJsonPrimitive() && v.getAsString().matches("[012]"))
                    rating[i].setSelection(v.getAsInt() + 1);
                }
                status.setText("请补充未确定的选项，核对后才会提交。");
              });
        });
    button(
        body,
        "检查我的空闲时间",
        true,
        () -> {
          Profile answers = new Profile();
          answers.earliest = minute(earliest);
          answers.latest = minute(latest);
          answers.budget = number(budget);
          answers.travel = new int[travel.length];
          answers.rating = new int[travel.length];
          for (int i = 0; i < travel.length; i++) {
            answers.rating[i] = rating[i].getSelectedItemPosition() - 1;
            if (answers.rating[i] < 0) throw new IllegalArgumentException("还没有选择是否去" + p.places[i]);
            answers.travel[i] = answers.rating[i] == 0 ? 0 : number(travel[i]);
          }
          work(
              () -> p.evaluate(answers, repo.load(), Time.now()),
              votes -> review(r, answers, votes));
        });
    button(body, "先不提交", false, () -> showRoom(r));
  }

  private void review(Room r, Profile answers, String votes) {
    StringBuilder b = new StringBuilder("以下评价会发给服务端，其他成员只看汇总。不会发送日程、位置或拒绝原因。\n");
    for (int i = 0; i < votes.length(); i++) {
      b.append("\n")
          .append(r.plan.description(i))
          .append(" · ")
          .append(votes.charAt(i) == '0' ? "不可行" : votes.charAt(i) == '1' ? "可以" : "首选");
    }
    boolean none = votes.matches("0+");
    if (none) b.insert(0, "现有条件下你无法参加任何一项。可以返回修改，或提交后商量新方案。\n");
    if (r.mine != null && !r.mine.equals(votes)) b.append("\n改动会清空已收到的确认。");
    confirm(
        "核对共享评价",
        b.toString(),
        "提交评价",
        () -> work(() -> client.vote(r, answers, votes, repo.load()), this::showRoom));
  }

  private void quick(LinearLayout box, EditText target, String... options) {
    LinearLayout row = new LinearLayout(this);
    box.addView(row);
    for (String option : options) {
      Button b = new Button(this);
      b.setText(option);
      b.setPadding(0, 0, 0, 0);
      b.setTextSize(14);
      b.setTextColor(green);
      row.addView(b, new LinearLayout.LayoutParams(0, dp(48), 1));
      b.setOnClickListener(v -> target.setText(option));
    }
  }

  private static void fill(EditText field, JsonObject data, String key, boolean time) {
    JsonElement v = data.get(key);
    if (v != null
        && v.isJsonPrimitive()
        && v.getAsString().matches(time ? "(?:[01][0-9]|2[0-3]):[0-5][0-9]" : "[0-9]{1,5}"))
      field.setText(v.getAsString());
  }
}
