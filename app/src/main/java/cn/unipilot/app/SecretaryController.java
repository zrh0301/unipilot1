package cn.unipilot.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import com.google.gson.Gson;
import java.util.*;

final class SecretaryController {
  private final Context app;
  private final Repository repo;
  private final Settings settings;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final Gson json = new Gson();
  Secretary.Memory memory = new Secretary.Memory();
  State state = new State();
  Secretary.Batch batch;
  List<ScheduleForm.Draft> review = new ArrayList<>();
  String reviewError = "";
  boolean loading = true, busy, retryable;
  private boolean retryLocalOnly;
  String status = "";
  Runnable listener;
  private int generation;
  private byte[] retryImage;
  ChatAttachment.Picture picture;

  SecretaryController(Context context) {
    app = context.getApplicationContext();
    repo = Repository.get(app);
    settings = new Settings(app);
    UniPilotApp.WORK.execute(
        () -> {
          try {
            String raw = settings.get("secretary-memory-v1");
            Secretary.Memory saved =
                raw.isEmpty() ? new Secretary.Memory() : json.fromJson(raw, Secretary.Memory.class);
            State loaded = repo.load();
            Reminders.reconcile(app, true);
            loaded = repo.load();
            final State ready = loaded;
            main.post(
                () -> {
                  memory = saved == null ? new Secretary.Memory() : saved;
                  if (memory.messages == null) memory.messages = new ArrayList<>();
                  if (memory.pending == null) memory.pending = new ArrayList<>();
                  if (memory.assumptions == null) memory.assumptions = new ArrayList<>();
                  state = ready;
                  loading = false;
                  emit();
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  loading = false;
                  message("上次数据暂时没有读出来，请先到设置检查，已有日程不会被覆盖。", true);
                  emit();
                });
          }
        });
  }

  void attach(Runnable listener) {
    this.listener = listener;
    emit();
  }

  void emit() {
    if (listener != null) listener.run();
  }

  private Secretary.Message message(String text, boolean local) {
    Secretary.Message message = new Secretary.Message("assistant", text, local);
    memory.messages.add(message);
    return message;
  }

  private void persist() {
    if (memory.messages.size() > 120)
      memory.messages =
          new ArrayList<>(
              memory.messages.subList(memory.messages.size() - 120, memory.messages.size()));
    String snapshot = json.toJson(memory);
    UniPilotApp.IO.execute(
        () -> {
          try {
            settings.set("secretary-memory-v1", snapshot);
          } catch (Exception ex) {
            main.post(
                () -> {
                  status = "本次对话暂未保存";
                  emit();
                });
          }
        });
  }

  void saveInput(String input) {
    memory.input = input;
  }

  void saveDraft() {
    if (!loading) persist();
  }

  Window selected() {
    return memory.selectedUntil > memory.selectedFrom
        ? new Window(memory.selectedFrom, memory.selectedUntil)
        : null;
  }

  void select(Window slot) {
    if (busy || loading) return;
    batch = null;
    retryImage = null;
    retryable = false;
    review.clear();
    reviewError = "";
    memory.pending.clear();
    memory.followUp = null;
    memory.document = null;
    memory.assumptions.clear();
    memory.selectedFrom = slot.start;
    memory.selectedUntil = slot.end;
    message(
                "这段时间是空着的，"
                    + Time.format(slot.start)
                    + " 到 "
                    + Time.clock(slot.end)
                    + "。告诉我想做什么，我来安排。",
                true)
            .contextBoundary =
        true;
    persist();
    emit();
  }

  void clearSelection() {
    if (busy) return;
    memory.selectedFrom = memory.selectedUntil = 0;
    batch = null;
    review.clear();
    reviewError = "";
    persist();
    emit();
  }

  void importFile(android.net.Uri uri) {
    if (busy || loading || uri == null) return;
    busy = true;
    retryable = false;
    status = "正在本机读取文件，扫描页将逐页识别";
    int ticket = ++generation;
    Secretary.Message uploaded = new Secretary.Message("user", "[文件] 正在读取…", false);
    memory.messages.add(uploaded);
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            String name = StudyFiles.name(app, uri);
            StudyFiles.Text file = StudyFiles.load(app, uri);
            main.post(
                () -> {
                  if (ticket != generation) return;
                  uploaded.text = "[文件] " + name;
                  acceptDocument(name, file.content);
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  if (ticket != generation) return;
                  busy = false;
                  status = "";
                  uploaded.text = "[文件] 读取未完成";
                  message(
                      ex.getMessage() != null && ex.getMessage().matches("(?s).*[一-龥].*")
                          ? ex.getMessage()
                          : "没有读到这个文件，请重新选择 PDF、DOCX 或文本文件。",
                      true);
                  persist();
                  emit();
                });
          }
        });
  }

  void importText(String name, String content) {
    if (busy || loading) return;
    memory.messages.add(new Secretary.Message("user", "[文件] " + name, false));
    acceptDocument(name, content);
  }

  private void acceptDocument(String name, String content) {
    busy = false;
    if (content.length() > 60000) {
      status = "";
      message("这个文件超过六万字，当前一次无法完整理解。请上传任务要求部分的文件。", true);
      persist();
      emit();
      return;
    }
    memory.document = new Secretary.Document(name, content);
    memory.followUp = null;
    retryImage = null;
    memory.selectedFrom = memory.selectedUntil = 0;
    persist();
    request(false);
  }

  void promptTask() {
    if (busy || loading) return;
    if (memory.followUp != null) cancelRecovery();
    message("要完成什么任务，什么时候前完成？也可以直接用加号上传要求文件，我来整理。", true);
    persist();
    emit();
  }

  void promptRecovery(Event event) {
    if (busy || loading) return;
    handleProgress(StudyFollowUp.select(event));
  }

  private void handleProgress(StudyFollowUp progress) {
    retryable = false;
    batch = null;
    review.clear();
    reviewError = "";
    memory.selectedFrom = memory.selectedUntil = 0;
    memory.followUp = progress.pending || progress.minutes > 0 ? progress : null;
    if (progress.pending || progress.minutes == 0) {
      message(progress.message, true);
      persist();
      emit();
      return;
    }
    busy = true;
    status = "正在核对补排空档";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            State fresh = repo.load();
            Secretary.Batch plan =
                Secretary.resume(
                    fresh, progress.eventId, progress.minutes, progress.from, Time.now());
            main.post(
                () -> {
                  state = fresh;
                  busy = false;
                  status = "";
                  batch = plan;
                  for (Event e : plan.entries()) review.add(new ScheduleForm.Draft(e));
                  message(plan.notes.get(0), true);
                  persist();
                  emit();
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  busy = false;
                  status = "";
                  message(
                      ex instanceof IllegalArgumentException
                          ? ex.getMessage()
                          : "暂时无法读取日程，请稍后重新规划。",
                      true);
                  persist();
                  emit();
                });
          }
        });
  }

  void send(String text) {
    String value = text.trim();
    if (picture != null && value.isEmpty()) value = "请读图，帮我提取需要安排的事项。有不明确的时间先问我。";
    if (busy || loading || value.isEmpty()) return;
    if (value.length() > 12000) {
      message("这段话有点长，一次先告诉我12000 字以内的事情吧。", true);
      emit();
      return;
    }
    retryImage = picture == null ? null : picture.jpeg;
    picture = null;
    Secretary.Message turn =
        new Secretary.Message("user", retryImage == null ? value : "[图片] " + value, false);
    memory.messages.add(turn);
    memory.input = "";
    if (batch != null
        && retryImage == null
        && value.matches("^(好|好的|可以|行|确认|确认安排|就这样|就这样安排|按这个安排|保存|保存日程)[吧啊呀。！!\\s]*$")) {
      turn.localOnly = batch.isRecovery();
      commit();
      return;
    }
    if (retryImage == null) {
      if (memory.followUp != null && value.matches("(取消|算了|不用了|不补了|取消补排)[。！!]*")) {
        turn.localOnly = true;
        cancelRecovery();
        return;
      }
      StudyFollowUp progress = StudyFollowUp.respond(state, memory.followUp, value, Time.now());
      if (progress != null) {
        turn.localOnly = true;
        handleProgress(progress);
        return;
      }
    }
    memory.followUp = null;
    persist();
    request(false);
  }

  void cancelRecovery() {
    if (busy) return;
    memory.followUp = null;
    batch = null;
    review.clear();
    reviewError = "";
    message("已取消补排，原计划保留。", true);
    persist();
    emit();
  }

  void retry() {
    if (!busy && !loading) request(retryLocalOnly);
  }

  void regenerate() {
    if (busy || loading) return;
    if (memory.followUp != null) handleProgress(memory.followUp);
    else request(true);
  }

  private void request(boolean localOnly) {
    busy = true;
    retryable = false;
    retryLocalOnly = false;
    status =
        localOnly
            ? "重新核对空档"
            : retryImage != null ? "正在识别并核对图片文字" : memory.document != null ? "正在后台理解任务文件" : "正在思考";
    int ticket = ++generation;
    final byte[] image = localOnly ? null : retryImage;
    Secretary.Memory snapshot = json.fromJson(json.toJson(memory), Secretary.Memory.class);
    batch = null;
    review.clear();
    reviewError = "";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          Secretary.Reply reply = null;
          Secretary.Batch planned = null;
          State fresh = null;
          String failure = null;
          AssistantErrors.Stage stage = AssistantErrors.Stage.CALENDAR;
          boolean cancelled = false;
          try {
            fresh = repo.load();
            if (localOnly) {
              reply = new Secretary.Reply();
              reply.text = "我重新核对了现在的空档。";
              reply.schedule = true;
              reply.items = snapshot.pending;
              reply.assumptions = snapshot.assumptions;
            } else {
              stage = AssistantErrors.Stage.MODEL;
              reply = SecretaryCloud.ask(settings.model(), snapshot, Time.now(), image);
            }
            List<Secretary.Item> tasks = reply.items.isEmpty() ? snapshot.pending : reply.items;
            if (!reply.keepSelection) snapshot.selectedFrom = snapshot.selectedUntil = 0;
            snapshot.pending = tasks;
            if (reply.schedule && !tasks.isEmpty()) {
              String missing = Secretary.missing(tasks);
              if (!missing.isEmpty()) reply.text = missing;
              else {
                stage = AssistantErrors.Stage.WEATHER;
                Map<String, RainForecast> weather = new HashMap<>();
                for (Secretary.Item item : tasks)
                  if (item.outdoor && !weather.containsKey(item.city)) {
                    main.post(
                        () -> {
                          if (ticket == generation) {
                            status = "正在看天气，避开下雨的时间";
                            emit();
                          }
                        });
                    WeatherClient.City city = WeatherClient.cities(item.city).get(0);
                    weather.put(item.city, WeatherClient.query(city, false));
                  }
                stage = AssistantErrors.Stage.PLANNING;
                try {
                  Window slot =
                      snapshot.selectedUntil > snapshot.selectedFrom
                          ? new Window(snapshot.selectedFrom, snapshot.selectedUntil)
                          : null;
                  planned = Secretary.preview(fresh, tasks, slot, weather, Time.now());
                } catch (IllegalArgumentException ex) {
                  reply.text = "我还没把它们写进日程。\n" + ex.getMessage();
                }
              }
            }
          } catch (Exception ex) {
            cancelled = ex instanceof UploadReview.Cancelled;
            failure =
                image != null
                        && ex instanceof Network.HttpFailure
                        && (((Network.HttpFailure) ex).status == 400
                            || ((Network.HttpFailure) ex).status == 415
                            || ((Network.HttpFailure) ex).status == 422)
                    ? "当前模型没有接受图片。请换用支持图片的模型后重试，或输入图片中的文字。"
                    : AssistantErrors.describe(ex, stage);
          }
          final Secretary.Reply result = reply;
          final Secretary.Batch proposed = planned;
          final State loaded = fresh;
          final boolean declined = cancelled;
          final String error = failure;
          final boolean retryPlan = reply != null && !snapshot.pending.isEmpty();
          main.post(
              () -> {
                if (ticket != generation) return;
                busy = false;
                status = "";
                if (loaded != null) state = loaded;
                if (result != null) retryImage = null;
                if (error != null) {
                  if (result != null) {
                    memory.pending = snapshot.pending;
                    memory.assumptions = result.assumptions;
                    memory.selectedFrom = snapshot.selectedFrom;
                    memory.selectedUntil = snapshot.selectedUntil;
                    message(result.text, false);
                  }
                  message(error, true);
                  if (declined) {
                    memory.document = null;
                    retryImage = null;
                    for (int i = memory.messages.size() - 1; i >= 0; i--) {
                      Secretary.Message m = memory.messages.get(i);
                      if ("user".equals(m.role)) {
                        m.localOnly = true;
                        break;
                      }
                    }
                  }
                  retryable = !declined;
                  retryLocalOnly = retryPlan;
                } else {
                  memory.pending = snapshot.pending;
                  memory.selectedFrom = snapshot.selectedFrom;
                  memory.selectedUntil = snapshot.selectedUntil;
                  memory.assumptions = result.assumptions;
                  message(result.text, false);
                  batch = proposed;
                  review.clear();
                  reviewError = "";
                  if (batch != null)
                    for (Event e : batch.entries()) review.add(new ScheduleForm.Draft(e));
                  if (batch != null) {
                    boolean projectsOnly =
                        batch.entries().stream().allMatch(e -> e.origin.projectTask);
                    StringBuilder summary =
                        new StringBuilder(projectsOnly ? "我按任务内容和已有空档分配了各步时间。" : "我建议这样安排\n");
                    for (Event e : batch.entries()) {
                      if (e.origin.projectTask) continue;
                      summary
                          .append("\n")
                          .append(Time.format(e.start))
                          .append("–")
                          .append(Time.clock(e.end))
                          .append("  ")
                          .append(e.title)
                          .append("\n")
                          .append("提前 ")
                          .append(e.origin.lead)
                          .append(" 分钟提醒");
                      if (!e.location.isEmpty()) summary.append(" · ").append(e.location);
                      if (e.origin.weather) summary.append("\n").append(e.origin.summary);
                      summary.append("\n");
                    }
                    Set<String> notes = new LinkedHashSet<>(result.assumptions);
                    if (!projectsOnly) notes.addAll(batch.notes);
                    for (String note : notes) summary.append("\n").append(note);
                    summary.append("\n确认后加入日程，你也可以直接告诉我哪里要改。");
                    message(summary.toString(), true);
                  }
                }
                persist();
                emit();
              });
        });
  }

  void commit() {
    if (busy || batch == null) return;
    List<Event> edited = new ArrayList<>();
    try {
      for (ScheduleForm.Draft draft : review) edited.add(draft.read());
    } catch (IllegalArgumentException ex) {
      reviewError = ex.getMessage();
      persist();
      emit();
      return;
    }
    final Secretary.Batch approved = batch;
    busy = true;
    reviewError = "";
    status = "正在核对并保存日程";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            Map<String, RainForecast> weather = reviewedWeather(edited, approved.forecasts(), null);
            State committed = reconcile(repo.commitSecretary(approved, edited, weather));
            main.post(
                () -> {
                  state = committed;
                  batch = null;
                  review.clear();
                  busy = false;
                  status = "";
                  memory.followUp = null;
                  if (!approved.isRecovery()) {
                    memory.pending.clear();
                    memory.document = null;
                    memory.assumptions.clear();
                  }
                  memory.lastSavedAt = Time.now();
                  memory.selectedFrom = memory.selectedUntil = 0;
                  message(
                              approved.isRecovery()
                                  ? "已补排，原时段已更新。"
                                      + (Reminders.notificationsAllowed(app)
                                          ? "提醒已同步更新。"
                                          : "请开启系统通知以接收提醒。")
                                  : Reminders.notificationsAllowed(app)
                                      ? "安排好了，已经加入你的日程。到时间我会提醒你，日程页也能随时查看。"
                                      : "日程已经安排好了。还需要允许系统通知，才能在开始前收到提醒。",
                              true)
                          .contextBoundary =
                      true;
                  persist();
                  emit();
                });
          } catch (Exception ex) {
            final String error = saveError(ex);
            main.post(
                () -> {
                  busy = false;
                  status = "";
                  reviewError = error;
                  persist();
                  emit();
                });
          }
        });
  }

  private State reconcile(State saved) {
    try {
      Reminders.reconcile(app, false);
      return repo.load();
    } catch (Exception ex) {
      return saved;
    }
  }

  private Map<String, RainForecast> reviewedWeather(
      List<Event> events, Map<String, RainForecast> cached, Event original) throws Exception {
    Map<String, RainForecast> result = new HashMap<>(cached);
    Map<String, RainForecast> cities = new HashMap<>();
    for (Event event : events) {
      if (event.origin == null
          || !event.origin.weather
          || (original != null && !ScheduleEdits.timeChanged(original, event))) continue;
      RainForecast forecast = result.get(event.id);
      if (forecast == null || forecast.risk(event.departure(), event.end, Time.now()) < 0) {
        String key = event.origin.city;
        forecast = cities.get(key);
        if (forecast == null) {
          try {
            forecast =
                WeatherClient.query(
                    new WeatherClient.City(key, event.origin.latitude, event.origin.longitude),
                    false);
          } catch (Exception ex) {
            throw new IllegalArgumentException(
                AssistantErrors.describe(ex, AssistantErrors.Stage.WEATHER));
          }
          cities.put(key, forecast);
        }
        result.put(event.id, forecast);
      }
    }
    return result;
  }

  private String saveError(Exception ex) {
    return ex instanceof IllegalArgumentException || ex instanceof IllegalStateException
        ? ex.getMessage()
        : "保存暂未完成，你的修改已保留，请稍后重试。";
  }

  void saveProjects(Secretary.Batch plan, java.util.function.Consumer<String> result) {
    if (busy || loading) {
      result.accept("请等当前操作结束后再保存。");
      return;
    }
    busy = true;
    status = "正在写入分日计划";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            State committed = reconcile(repo.commitSecretary(plan));
            main.post(
                () -> {
                  state = committed;
                  busy = false;
                  status = "";
                  emit();
                  result.accept(null);
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  busy = false;
                  status = "";
                  emit();
                  result.accept(saveError(ex));
                });
          }
        });
  }

  void edit(Event event, java.util.function.Consumer<String> result) {
    if (busy || loading) {
      result.accept("请等当前操作结束后再保存。");
      return;
    }
    busy = true;
    status = "正在保存修改";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            State before = repo.load();
            Event original = before.event(event.id);
            if (original == null || original.version != event.version)
              throw new IllegalStateException("这项日程已经被修改，请关闭后重新打开");
            Map<String, RainForecast> weather =
                reviewedWeather(Collections.singletonList(event), Collections.emptyMap(), original);
            State committed = reconcile(repo.editSchedule(event, weather));
            main.post(
                () -> {
                  state = committed;
                  busy = false;
                  status = "";
                  emit();
                  result.accept(null);
                });
          } catch (Exception ex) {
            final String error = saveError(ex);
            main.post(
                () -> {
                  busy = false;
                  status = "";
                  emit();
                  result.accept(error);
                });
          }
        });
  }

  void refresh() {
    if (loading || busy) return;
    UniPilotApp.WORK.execute(
        () -> {
          try {
            Reminders.reconcile(app, false);
            State current = repo.load();
            main.post(
                () -> {
                  if (!busy && current.revision >= state.revision) {
                    state = current;
                    emit();
                  }
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  status = "日程暂未刷新";
                  emit();
                });
          }
        });
  }

  void change(Event event, boolean done) {
    if (busy) return;
    busy = true;
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            State old = repo.load();
            repo.mutate(
                old.revision,
                s -> {
                  Event current = s.event(event.id);
                  if (current == null || !current.active() || current.version != event.version)
                    throw new IllegalArgumentException("活动已变化");
                  current.done = done;
                  current.cancelled = !done;
                  current.version++;
                  s.log((done ? "完成" : "取消") + "「" + event.title + "」", Time.now());
                });
            Reminders.reconcile(app, false);
            State changed = repo.load();
            main.post(
                () -> {
                  state = changed;
                  busy = false;
                  emit();
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  busy = false;
                  status = "这项安排已经有变化，请刷新后再试";
                  emit();
                });
          }
        });
  }

  void clear() {
    if (busy) return;
    memory = new Secretary.Memory();
    retryImage = null;
    picture = null;
    batch = null;
    review.clear();
    reviewError = "";
    retryable = false;
    persist();
    emit();
  }
}
