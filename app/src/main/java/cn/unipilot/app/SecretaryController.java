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
  SecretaryProfile profile = new SecretaryProfile();
  CheckIns checks = new CheckIns();
  static final String PROFILE = "secretary-profile-v1";
  final ChatChanges changes = new ChatChanges(this);
  Secretary.Batch batch;
  final List<Replanning.Option> options = new ArrayList<>();
  final List<Event> cancellationChoices = new ArrayList<>();
  List<ScheduleForm.Draft> review = new ArrayList<>();
  String reviewError = "";
  boolean loading = true, busy, retryable;
  private boolean retryLocalOnly;
  private Event retryCancellation;
  private final Set<Long> skippedStarts = new HashSet<>();
  String status = "";
  Runnable listener;
  private int generation;
  private java.util.concurrent.Future<?> planning, reading;
  private byte[] retryImage;
  ChatAttachment.Picture picture;

  SecretaryController(Context context) {
    app = context.getApplicationContext();
    repo = Repository.get(app);
    settings = new Settings(app);
    UniPilotApp.WORK.execute(
        () -> {
          try {
            CheckIns initial = CheckInManager.load(app);
            String storedProfile = settings.get(PROFILE);
            SecretaryProfile personal =
                storedProfile.isEmpty()
                    ? new SecretaryProfile()
                    : json.fromJson(storedProfile, SecretaryProfile.class);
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
                  retryable = memory.document != null && memory.document.once;
                  if (memory.readingFile) {
                    memory.readingFile = false;
                    memory.retryFile = true;
                    for (Secretary.Message m : memory.messages)
                      if ("[文件] 正在读取…".equals(m.text)) m.text = "[文件] 读取中断";
                    message("上次读取中断，请重新选择文件。不会自动发送。", true);
                    persist();
                  }
                  checks = initial;
                  profile = personal;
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
    changes.reset();
    memory.lastEventIds.clear();
    batch = null;
    options.clear();
    cancellationChoices.clear();
    retryImage = null;
    retryable = false;
    review.clear();
    reviewError = "";
    memory.pending.clear();
    memory.conflict = false;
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
    changes.reset();
    memory.selectedFrom = memory.selectedUntil = 0;
    batch = null;
    options.clear();
    cancellationChoices.clear();
    review.clear();
    reviewError = "";
    persist();
    emit();
  }

  // A failed excerpt may be sent again only by choosing Retry on that same turn.
  private void discardExcerptRetry() {
    if (memory.document != null && memory.document.once) {
      memory.document = null;
      retryable = false;
    }
  }

  boolean readingFile() {
    return reading != null;
  }

  void cancelReading() {
    if (reading == null) return;
    generation++;
    reading.cancel(true);
    reading = null;
    memory.readingFile = false;
    busy = false;
    status = "";
    for (Secretary.Message m : memory.messages)
      if ("[文件] 正在读取…".equals(m.text)) m.text = "[文件] 已取消";
    localMessage("已停止读取，这份资料没有发送。");
  }

  void importFile(android.net.Uri uri, boolean excerpts) {
    if (busy || loading || uri == null) return;
    busy = true;
    discardExcerptRetry();
    memory.readingFile = true;
    memory.retryFile = false;
    retryable = false;
    status = "正在本机读取文件，扫描页将逐页识别";
    int ticket = ++generation;
    Secretary.Message uploaded = new Secretary.Message("user", "[文件] 正在读取…", true);
    memory.messages.add(uploaded);
    persist();
    reading =
        UniPilotApp.WORK.submit(
            () -> {
              try {
                String name = StudyFiles.name(app, uri);
                StudyFiles.Text file =
                    StudyFiles.load(
                        app,
                        uri,
                        (page, total) ->
                            main.post(
                                () -> {
                                  if (ticket != generation || reading == null) return;
                                  status = "正在本机识别第 " + page + " / " + total + " 页";
                                  emit();
                                }));
                boolean stage = excerpts || file.content.length() > 60000;
                String safe =
                    stage
                        ? PrivateTerms.hide(
                            PrivacyFilter.mask(file.content), settings.get(PrivateTerms.KEY))
                        : file.content;
                main.post(
                    () -> {
                      if (ticket != generation) return;
                      reading = null;
                      memory.readingFile = false;
                      busy = false;
                      status = "";
                      if (stage) {
                        uploaded.text = "[文件] 本机选段";
                        memory.staged = new Secretary.Document("本机选段", safe);
                        localMessage(
                            (file.content.length() > 60000 ? "文件超过六万字，可以分段选择。" : "")
                                + "已在本机打开，还没发送。请选出要分析的部分。");
                      } else {
                        uploaded.localOnly = false;
                        uploaded.text = "[文件] " + name;
                        acceptDocument(name, safe, false);
                      }
                    });
              } catch (Exception ex) {
                main.post(
                    () -> {
                      if (ticket != generation) return;
                      reading = null;
                      busy = false;
                      memory.readingFile = false;
                      memory.retryFile = true;
                      status = "";
                      uploaded.text = "[文件] 读取未完成";
                      localMessage(
                          ex instanceof IllegalArgumentException
                                  || ex instanceof java.io.IOException
                                      && ex.getMessage() != null
                                      && ex.getMessage().matches("(?s).*[一-龥].*")
                              ? ex.getMessage()
                              : "没有读到这个文件，请重新选择 PDF、DOCX 或文本文件。");
                    });
              }
            });
    emit();
  }

  void submitExcerpt(String content) {
    if (busy || loading || memory.staged == null || content.isEmpty() || content.length() > 60000)
      return;
    memory.staged = null;
    memory.messages.add(new Secretary.Message("user", "[文件] 已核对选段", false));
    acceptDocument("已核对选段", content, true);
  }

  void removeMaterial(boolean staged) {
    if (busy) return;
    if (staged) memory.staged = null;
    else {
      memory.document = null;
      retryable = false;
    }
    memory.retryFile = false;
    localMessage(staged ? "已移除本机选段材料。" : "后续对话不再附上这份资料。");
  }

  void importText(String name, String content) {
    if (busy || loading) return;
    discardExcerptRetry();
    memory.messages.add(new Secretary.Message("user", "[文件] " + name, false));
    acceptDocument(name, content, false);
  }

  private void acceptDocument(String name, String content, boolean once) {
    changes.reset();
    memory.lastEventIds.clear();
    busy = false;
    if (content.length() > 60000) {
      status = "";
      message("这个文件超过六万字，当前一次无法完整理解。请上传任务要求部分的文件。", true);
      persist();
      emit();
      return;
    }
    memory.document = new Secretary.Document(name, content);
    memory.document.once = once;
    memory.conflict = false;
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

  Event checkIn() {
    if (busy
        || loading
        || batch != null
        || !memory.pending.isEmpty()
        || memory.followUp != null
        || memory.document != null
        || !changes.choices.isEmpty()
        || !cancellationChoices.isEmpty()
        || selected() != null
        || retryable) return null;
    return checks.due(state, Time.now());
  }

  void updateChecks(java.util.function.Consumer<CheckIns> edit) {
    if (busy || loading) return;
    busy = true;
    status = "正在更新跟进设置";
    emit();
    UniPilotApp.IO.execute(
        () -> {
          try {
            synchronized (repo) {
              CheckIns updated = CheckInManager.load(app);
              edit.accept(updated);
              CheckInManager.save(app, updated);
              CheckInManager.reconcile(app, repo.load(), false);
              main.post(
                  () -> {
                    checks = updated;
                    busy = false;
                    status = "";
                    emit();
                  });
            }
          } catch (Exception ex) {
            main.post(
                () -> {
                  busy = false;
                  status = "未能更新跟进提醒，请检查通知权限";
                  emit();
                });
          }
        });
  }

  void remaining(Event e, int minutes) {
    if (loading || busy) return;
    StudyFollowUp progress = StudyFollowUp.select(e);
    if (minutes > 0) {
      progress.minutes = minutes;
      progress.pending = false;
    }
    handleProgress(progress);
  }

  void promptRecovery(Event event) {
    if (busy || loading) return;
    handleProgress(StudyFollowUp.select(event));
  }

  private void handleProgress(StudyFollowUp progress) {
    changes.reset();
    memory.lastEventIds.clear();
    retryable = false;
    batch = null;
    options.clear();
    cancellationChoices.clear();
    review.clear();
    reviewError = "";
    memory.selectedFrom = memory.selectedUntil = 0;
    memory.followUp = progress.pending || progress.minutes > 0 ? progress : null;
    if (progress.finished) {
      Event completed = state.event(progress.eventId);
      if (completed != null && completed.version == progress.version)
        changes.choices.put("标记完成", () -> change(completed, true, true));
    }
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
            Event current = fresh.event(progress.eventId);
            if (current == null || progress.version > 0 && current.version != progress.version)
              throw new IllegalArgumentException("这段安排刚有变化，请重新选择。");
            Secretary.Batch plan =
                Secretary.resume(
                    fresh, progress.eventId, progress.minutes, progress.from, Time.now(), profile);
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

  void saveProfile(SecretaryProfile updated, String feedback) {
    if (busy || loading) return;
    busy = true;
    status = "正在本机保存偏好";
    emit();
    UniPilotApp.IO.execute(
        () -> {
          try {
            settings.set(PROFILE, json.toJson(updated));
            main.post(
                () -> {
                  profile = updated;
                  busy = false;
                  status = "";
                  if (!feedback.isEmpty()) localMessage(feedback);
                  else emit();
                });
          } catch (Exception failure) {
            main.post(
                () -> {
                  busy = false;
                  status = "偏好未保存，请重试";
                  emit();
                });
          }
        });
  }

  private boolean personalCommand(String value, Secretary.Message turn) {
    String text = value.replaceFirst("[？?。！!]+$", "").trim();
    if (text.matches("(你记得什么|你记住了什么|你对我了解多少|我的偏好|查看记忆|我的习惯)")) {
      turn.localOnly = true;
      localMessage(profile.describe());
      return true;
    }
    if (text.matches("(?:以后)?(?:说话|回答|回复)(?:请)?(?:简洁|简短|温和|温柔|自然)(?:点|一点|些)?")) {
      turn.localOnly = true;
      SecretaryProfile updated = json.fromJson(json.toJson(profile), SecretaryProfile.class);
      updated.tone = text.matches(".*(简洁|简短).*") ? 1 : text.contains("自然") ? 0 : 2;
      saveProfile(
          updated,
          updated.tone == 1 ? "好，之后我说重点。" : updated.tone == 2 ? "好，我会说得更温和些。" : "好，之后我们自然聊。");
      return true;
    }
    boolean forget = text.matches("(?:请)?(?:忘掉|忘记|删除偏好).+");
    if (!forget && !text.matches("(?:请|帮我)?(?:记住|记一下|以后默认|以后每天|以后.+(?:排在|放在|安排在)).*")) return false;
    turn.localOnly = true;
    SecretaryProfile next = json.fromJson(json.toJson(profile), SecretaryProfile.class);
    try {
      if (forget) {
        String key = text.replaceFirst("^(?:请)?(?:忘掉|忘记|删除偏好)[，,：: ]*", "");
        if (next.forget(key)) saveProfile(next, "已从长期记忆移除。");
        else localMessage("没有找到这条记忆。你可以在设置里的「秘书对我的了解」查看和删除。");
      } else {
        String note = text.replaceFirst("^(?:请|帮我)?(?:记住|记一下|以后)[，,：: ]*", "");
        saveProfile(next, "记住了。" + next.remember(note));
      }
    } catch (IllegalArgumentException ex) {
      localMessage(ex.getMessage());
    }
    return true;
  }

  private List<Event> currentDraft() {
    List<Event> proposed = new ArrayList<>();
    for (ScheduleForm.Draft draft : review) proposed.add(draft.read());
    return proposed;
  }

  String loadWarning() {
    if (review.stream().noneMatch(d -> d.original.origin != null && d.original.origin.projectTask))
      return "";
    try {
      return PlanReasons.overload(state, currentDraft(), profile);
    } catch (IllegalArgumentException invalid) {
      return invalid.getMessage();
    }
  }

  String explanation() {
    if (batch == null) return "先告诉我要安排什么，有草稿后我就能解释取舍。";
    try {
      return PlanReasons.explain(state, batch, currentDraft(), profile);
    } catch (IllegalArgumentException ex) {
      return ex.getMessage();
    }
  }

  Dialogue.Question question() {
    if (busy
        || loading
        || batch != null
        || memory.followUp != null
        || !changes.choices.isEmpty()
        || !cancellationChoices.isEmpty()
        || retryable) return null;
    return Dialogue.next(memory.pending, Time.now());
  }

  private void previewPause(long until) {
    if (busy || loading) return;
    if (batch != null || !memory.pending.isEmpty() || memory.followUp != null) {
      localMessage("还有一份草稿等你核对，先处理它，再来调整已保存的安排。");
      return;
    }
    changes.choices.clear();
    busy = true;
    retryable = false;
    status = "正在查找这段时间受影响的任务";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            State latest = repo.load();
            Secretary.Batch plan = Secretary.shift(latest, profile, until, Time.now());
            main.post(
                () -> {
                  state = latest;
                  discardProposal();
                  busy = false;
                  status = "";
                  batch = plan;
                  for (Event e : plan.entries()) review.add(new ScheduleForm.Draft(e));
                  localMessage(
                      "我试着把 "
                          + Time.format(until)
                          + " 前受影响的 "
                          + review.size()
                          + " 项灵活任务往后挪了。确认前不改日程。"
                          + (plan.notes.isEmpty() ? "" : "\n" + String.join("\n", plan.notes)));
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  busy = false;
                  status = "";
                  localMessage(
                      ex instanceof IllegalArgumentException
                          ? ex.getMessage()
                          : "没有读到最新日程，原安排未改动。");
                });
          }
        });
  }

  private boolean dayCommand(String text, Secretary.Message turn) {
    String s = text.replaceAll("\\s+", "").replaceFirst("[？?。！!]+$", "");
    if (s.matches("(?:(?:帮我)?复盘(?:一下)?(?:今天|这周|近七天)?|今日复盘|今天的?复盘|本周复盘|近七天复盘|一周复盘|周报|我今天完成了多少)")) {
      turn.localOnly = true;
      localMessage(DayReview.summary(state, Time.now(), s.contains("周") || s.contains("七天")));
      return true;
    }
    if (batch != null && batch.isShift()) {
      turn.localOnly = true;
      if (s.matches("取消|算了|先不改|保留原日程|撤销|不改了")) keepCalendar();
      else localMessage("这次会同时改动已经保存的安排，请在下面核对后点「确认调整」或「保留原日程」。");
      return true;
    }
    if (s.matches("(?:我|今天|我今天)?(?:有点|好|太|很)?(?:累|疲惫|焦虑|没状态|不想动)(?:了|啊)?")) {
      turn.localOnly = true;
      if (batch == null && memory.pending.isEmpty() && memory.followUp == null) {
        changes.choices.clear();
        changes.choices.put("休息 30 分钟", () -> previewPause(Time.now() + 30));
        changes.choices.put("休息 1 小时", () -> previewPause(Time.now() + 60));
        changes.choices.put(
            "今天剩下的改到明天", () -> previewPause(Time.at(Time.today().plusDays(1), 0, 0)));
        localMessage("辛苦了。要不要先喘口气？我可以看看哪些任务能挪一挪，等你点头再改。");
      } else localMessage("辛苦了。先歇一会儿吧，我把这份草稿留着。你也可以告诉我想缩短哪一项。");
      return true;
    }
    try {
      long until = DayReview.restUntil(s, Time.now());
      if (until == 0) return false;
      turn.localOnly = true;
      previewPause(until);
    } catch (IllegalArgumentException ex) {
      turn.localOnly = true;
      localMessage(ex.getMessage());
    }
    return true;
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
    discardExcerptRetry();
    retryImage = picture == null ? null : picture.jpeg;
    picture = null;
    Secretary.Message turn =
        new Secretary.Message("user", retryImage == null ? value : "[图片] " + value, false);
    memory.messages.add(turn);
    memory.input = "";
    if (retryImage == null && personalCommand(value, turn)) return;
    if (retryImage == null) {
      if (value.matches("(?:你)?(?:为什么这么排|为什么这样排|为什么这样安排|为什么选这个时间|排程依据|解释一下安排|为什么这么安排)[呢？?。！!]*")) {
        turn.localOnly = true;
        localMessage(explanation());
        return;
      }
      String quick = Dialogue.local(value, state, profile, Time.now());
      if (quick != null) {
        turn.localOnly = true;
        localMessage(quick);
        return;
      }
      Dialogue.Question question = question();
      if (question != null && question.answer(value)) {
        turn.localOnly = true;
        String next = Secretary.missing(memory.pending);
        if (next.isEmpty()) {
          persist();
          request(true);
        } else localMessage(next);
        return;
      }
    }
    if (retryImage == null
        && value.matches(
            "(早安|早上好|今日简报|今日日程|今天|明天|今天有什么安排|明天有什么安排|今天的安排|明天的安排|今天还有什么安排|看看今天的日程|今天有啥安排)[？?。！!]*")
        && !value.matches("(今天|明天)[？?。！!]*")) {
      turn.localOnly = true;
      localMessage(CheckIns.brief(state, Time.now(), value.startsWith("明天"), true));
      return;
    }
    if (retryImage == null && dayCommand(value, turn)) return;
    Event check = checkIn();
    if (retryImage == null
        && check != null
        && value.matches("(做完了|完成了|已完成|没开始|还差一点|先不问了|不用跟进)[。！!]*")) {
      turn.localOnly = true;
      if (value.matches("(完成了|做完了|已完成).*")) change(check, true);
      else if (value.startsWith("没开始")) remaining(check, (int) (check.end - check.start));
      else if (value.startsWith("还差")) remaining(check, 0);
      else updateChecks(p -> p.dismiss(check, Time.now()));
      return;
    }
    if (retryImage == null && memory.followUp == null && changes.handle(value, turn)) return;
    if ((batch != null || !options.isEmpty())
        && retryImage == null
        && value.matches("^(好|好的|可以|行|确认|确认安排|就这样|就这样安排|按这个安排|保存|保存日程)[吧啊呀。！!\\s]*$")) {
      if (batch == null) {
        turn.localOnly = true;
        useOption(options.get(0));
        return;
      }
      if (batch.cancellation() != null) {
        turn.localOnly = true;
        localMessage("这次会取消已有日程，请在卡片上核对后点确认。");
        return;
      }
      if (batch.originalEdit() != null) {
        turn.localOnly = true;
        localMessage("这会替换已经保存的日程，请核对卡片后点「确认改期」。");
        return;
      }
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
      if (memory.followUp == null) {
        if (!options.isEmpty() && value.matches("(?:选|就选)?第[一二三123]个[吧。！!]*")) {
          turn.localOnly = true;
          int choice =
              ChineseTime.number(value.substring(value.indexOf("第") + 1, value.indexOf("个")));
          if (choice <= options.size()) useOption(options.get(choice - 1));
          else localMessage("目前只有" + options.size() + "个备选时间，请点选一个。");
          return;
        }
        String title = Replanning.cancelTitle(value);
        if (!title.isEmpty()) {
          turn.localOnly = true;
          if (captureDraft()) proposeCancellation(title, value);
          return;
        }
        if (!memory.pending.isEmpty()
            && value.matches(
                "(?:请|帮我|再)?(?:重新规划|重排|重新安排|换个时间|换一个时间|换一个|换个方案|换个时段|改个时间)(?:吧|一下)?[。！!]*")) {
          turn.localOnly = true;
          regenerate();
          return;
        }
      }
      StudyFollowUp progress = StudyFollowUp.respond(state, memory.followUp, value, Time.now());
      if (progress != null) {
        turn.localOnly = true;
        handleProgress(progress);
        return;
      }
    }
    if (!captureDraft(true)) {
      turn.localOnly = true;
      return;
    }
    memory.followUp = null;
    changes.reset();
    memory.lastEventIds.clear();
    persist();
    request(false);
  }

  void cancelRecovery() {
    if (busy) return;
    memory.followUp = null;
    batch = null;
    options.clear();
    cancellationChoices.clear();
    review.clear();
    reviewError = "";
    message("已取消补排，原计划保留。", true);
    persist();
    emit();
  }

  void localMessage(String text) {
    message(text, true);
    persist();
    emit();
  }

  void discardProposal() {
    changes.choices.clear();
    batch = null;
    options.clear();
    cancellationChoices.clear();
    review.clear();
    reviewError = "";
  }

  void keepCalendar() {
    if (busy) return;
    discardProposal();
    localMessage("好，我保留原日程。");
  }

  // A visible editable draft takes precedence over the model's older proposal.
  boolean captureDraft() {
    return captureDraft(false);
  }

  private boolean captureDraft(boolean onlyManual) {
    if (batch == null || memory.pending.isEmpty()) return true;
    Map<Secretary.Item, Event> visible = new LinkedHashMap<>();
    try {
      for (ScheduleForm.Draft draft : review) {
        String source = batch.sourceId(draft.original.id);
        if (source == null
            || onlyManual && draft.values.equals(new ScheduleForm.Draft(draft.original).values))
          continue;
        Event e = draft.read();
        if (e.origin.lead == 0) throw new IllegalArgumentException("重新规划需至少提前 1 分钟提醒，保存前可再改为 0。");
        for (Secretary.Item item : memory.pending) if (source.equals(item.id)) visible.put(item, e);
      }
    } catch (IllegalArgumentException ex) {
      reviewError = ex.getMessage();
      emit();
      return false;
    }
    visible.forEach(
        (task, e) -> {
          Set<String> fields = task.localFields;
          if (!task.title.equals(e.title)) fields.add("title");
          if (!Objects.equals(task.place, e.location)) fields.add("place");
          if (task.minutes != e.end - e.start) fields.add("minutes");
          if (!task.leadSpecified || task.lead != e.origin.lead) fields.add("lead");
          if (!task.deadline.equals(e.origin.deadline == 0 ? "" : Time.format(e.origin.deadline)))
            fields.add("deadline");
          if (!task.start.equals(Time.format(e.start)))
            Collections.addAll(fields, "start", "date", "from", "until");
          ChatChanges.copyFields(task, e);
        });
    return true;
  }

  private static String activityName(String title) {
    return title.replaceAll("\\s+", "").replace("阅读", "读");
  }

  private void proposeCancellation(String title, String value) {
    retryable = false;
    batch = null;
    review.clear();
    options.clear();
    cancellationChoices.clear();
    // Only a direct user command can pick an event. Do not let a model or attachment name one.
    if (value.startsWith("优先") || value.startsWith("先")) {
      String first = value.split("[，,。]", 2)[0].replaceFirst("^(优先|先)", "").trim();
      Secretary.Item priority = null;
      for (Secretary.Item item : memory.pending) {
        if (activityName(first).equals(activityName(item.title))) {
          if (priority != null) {
            priority = null;
            break;
          }
          priority = item;
        }
      }
      if (priority == null) {
        localMessage("我还不确定要优先安排哪一项，原日程已保留。请告诉我事项和时长。");
        return;
      }
      memory.pending.remove(priority);
      memory.pending.add(0, priority);
    }
    for (Event e : state.events)
      if (e.active() && e.end > Time.now() && e.title.replaceAll("\\s+", "").equals(title))
        cancellationChoices.add(e.copy());
    if (cancellationChoices.isEmpty()) {
      List<Secretary.Item> draft = new ArrayList<>();
      for (Secretary.Item item : memory.pending)
        if (item.title.replaceAll("\\s+", "").equals(title)) draft.add(item);
      if (draft.size() == 1) {
        memory.pending.remove(draft.get(0));
        if (!memory.pending.isEmpty()) request(true);
        else {
          message("已移除还没保存的草稿，原日程没有变化。", true).contextBoundary = true;
          memory.document = null;
          persist();
          emit();
        }
      } else localMessage("没找到唯一可取消的「" + title + "」。原日程没有变化，请核对名称或到日程页选择。");
    } else if (cancellationChoices.size() == 1) {
      cancelAndPlan(cancellationChoices.get(0));
    } else localMessage("有几项同名的「" + title + "」，你想取消哪一次？");
  }

  void cancelAndPlan(Event target) {
    if (busy) return;
    request(true, false, target);
  }

  void useOption(Replanning.Option option) {
    if (busy || !options.contains(option)) return;
    memory.pending = option.items;
    if (option.release) memory.selectedFrom = memory.selectedUntil = 0;
    request(true, false, option.batch.cancellation());
  }

  void retry() {
    if (!busy && !loading && retryable) request(retryLocalOnly, false, retryCancellation);
  }

  void regenerate() {
    if (busy || loading) return;
    if (memory.followUp != null) handleProgress(memory.followUp);
    else if (!options.isEmpty()) useOption(options.get(0));
    else if (!memory.pending.isEmpty() && captureDraft())
      request(true, true, batch == null ? null : batch.cancellation());
  }

  private static String explainOptions(
      String reason,
      List<Secretary.Item> tasks,
      Replanning.Option first,
      Event cancel,
      Window slot) {
    if (cancel != null) return "即使取消「" + cancel.title + "」，原时间也排不下。可以换到以下时段，确认前不会改动日程。";
    if (tasks.size() == 1 && !tasks.get(0).start.isEmpty() && !tasks.get(0).longTerm) {
      Secretary.Item task = tasks.get(0);
      long wanted = Time.parse(task.start), next = Time.parse(first.items.get(0).start);
      long delta = next - wanted;
      if (Math.abs(delta) <= 15 && delta != 0)
        return "保留原日程，"
            + (delta > 0 ? "推迟 " : "提前 ")
            + Math.abs(delta)
            + " 分钟就能排下。建议 "
            + Time.clock(next)
            + "–"
            + Time.clock(next + task.minutes)
            + " "
            + task.title
            + "，可以吗？";
      if (delta == 1440) return "今天没有合适的空档，明天同一时间可以。要改到明天吗？";
    }
    if (reason.contains("放不进选中的空档") && slot != null)
      reason = "你选的空档是 " + Time.clock(slot.start) + "–" + Time.clock(slot.end) + "。";
    else reason = reason.replace("，请改时间或使用灵活安排", "。");
    return reason + "\n我找到了其他可用时间，选一个看看？";
  }

  private void request(boolean localOnly) {
    request(localOnly, false, null);
  }

  boolean canStop() {
    return busy && planning != null;
  }

  void stopWaiting() {
    if (!canStop()) return;
    generation++;
    planning.cancel(true);
    planning = null;
    busy = false;
    status = "";
    retryImage = null;
    memory.document = null;
    for (int i = memory.messages.size() - 1; i >= 0; i--) {
      Secretary.Message m = memory.messages.get(i);
      if ("user".equals(m.role)) {
        m.localOnly = true;
        break;
      }
    }
    localMessage("好，先停在这里。日程没变，想怎么改？");
  }

  void request(boolean localOnly, boolean replan, Event cancel) {
    final String feedback = changes.feedback;
    changes.feedback = "";
    changes.choices.clear();
    final List<Event> previous =
        replan && batch != null ? batch.entries() : Collections.emptyList();
    if (!replan) skippedStarts.clear();
    if (previous.size() == 1 && memory.pending.size() == 1 && !memory.pending.get(0).longTerm) {
      skippedStarts.add(previous.get(0).start);
      if (!memory.pending.get(0).start.isEmpty())
        skippedStarts.add(Time.parse(memory.pending.get(0).start));
    }
    Set<Long> skipped = new HashSet<>(skippedStarts);
    busy = true;
    retryable = false;
    retryLocalOnly = false;
    retryCancellation = null;
    status =
        localOnly
            ? "重新核对空档"
            : retryImage != null ? "正在识别并核对图片文字" : memory.document != null ? "正在后台理解任务文件" : "正在思考";
    int ticket = ++generation;
    final byte[] image = localOnly ? null : retryImage;
    Secretary.Memory snapshot = json.fromJson(json.toJson(memory), Secretary.Memory.class);
    snapshot.tone = profile.tone;
    batch = null;
    options.clear();
    cancellationChoices.clear();
    review.clear();
    reviewError = "";
    planning =
        UniPilotApp.WORK.submit(
            () -> {
              Secretary.Reply reply = null;
              Secretary.Batch planned = null;
              State fresh = null;
              String failure = null;
              AssistantErrors.Stage stage = AssistantErrors.Stage.CALENDAR;
              boolean cancelled = false, localReply = localOnly;
              List<Replanning.Option> alternatives = new ArrayList<>();
              try {
                fresh = repo.load();
                if (localOnly) {
                  reply = new Secretary.Reply();
                  reply.text = cancel != null ? "我把调整放在下面了。确认前，原日程和提醒都保留。" : "我核对了最新的空档。";
                  reply.schedule = true;
                  reply.items = snapshot.pending;
                  if (!feedback.isEmpty() && cancel == null) reply.text = feedback;
                  reply.assumptions = snapshot.assumptions;
                } else {
                  stage = AssistantErrors.Stage.MODEL;
                  Settings.ModelConfig config = settings.model();
                  Secretary.Item simple = null;
                  if ((config.endpoint.trim().isEmpty()
                          || config.key.trim().isEmpty()
                          || config.model.trim().isEmpty())
                      && image == null
                      && snapshot.document == null
                      && snapshot.pending.isEmpty()
                      && !snapshot.messages.isEmpty()) {
                    simple =
                        Replanning.simple(
                            snapshot.messages.get(snapshot.messages.size() - 1).text,
                            Time.now(),
                            snapshot.selectedUntil > snapshot.selectedFrom
                                ? new Window(snapshot.selectedFrom, snapshot.selectedUntil)
                                : null);
                  }
                  if (simple != null) {
                    localReply = true;
                    reply = new Secretary.Reply();
                    reply.schedule = true;
                    reply.text = "我在手机上帮你排好了草稿。";
                    reply.items.add(simple);
                  } else reply = SecretaryCloud.ask(config, snapshot, Time.now(), image);
                }
                if (!localOnly && !reply.items.isEmpty())
                  SecretaryCloud.retainCardEdits(snapshot, reply.items);
                List<Secretary.Item> tasks = reply.items.isEmpty() ? snapshot.pending : reply.items;
                if (!reply.keepSelection) snapshot.selectedFrom = snapshot.selectedUntil = 0;
                for (Secretary.Item item : tasks) item.profile = profile;
                snapshot.pending = tasks;
                if (reply.schedule && (!tasks.isEmpty() || cancel != null)) {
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
                    long now = Time.now();
                    Window slot =
                        snapshot.selectedUntil > snapshot.selectedFrom
                            ? new Window(snapshot.selectedFrom, snapshot.selectedUntil)
                            : null;
                    if (cancel != null
                        && slot != null
                        && !tasks.isEmpty()
                        && !tasks.get(0).start.isEmpty()
                        && (Time.parse(tasks.get(0).start) - tasks.get(0).travel < slot.start
                            || Time.parse(tasks.get(0).start) + tasks.get(0).minutes > slot.end)) {
                      // The selected gap was calculated with the event that the user now wants
                      // removed.
                      slot = null;
                      snapshot.selectedFrom = snapshot.selectedUntil = 0;
                    }
                    try {
                      planned = Secretary.previewChange(fresh, cancel, tasks, slot, weather, now);
                    } catch (IllegalArgumentException ex) {
                      localReply = true;
                      reply.text = ex.getMessage();
                    }
                    if (planned == null || replan && !previous.isEmpty()) {
                      try {
                        alternatives.addAll(
                            Replanning.options(
                                fresh, tasks, slot, cancel, weather, now, previous, skipped));
                      } catch (IllegalArgumentException invalid) {
                        reply.text = invalid.getMessage();
                      }
                      if (replan && !alternatives.isEmpty()) {
                        Replanning.Option chosen = alternatives.get(0);
                        snapshot.pending = chosen.items;
                        if (chosen.release) snapshot.selectedFrom = snapshot.selectedUntil = 0;
                        planned = chosen.batch;
                        reply.text = "这次建议 " + chosen.label + "。时长和截止要求不变。";
                        alternatives.clear();
                      } else if (!alternatives.isEmpty()) {
                        reply.text =
                            explainOptions(reply.text, tasks, alternatives.get(0), cancel, slot);
                      } else if (replan && planned != null && !previous.isEmpty()) {
                        reply.text = "按现在的时长和截止要求，我没找到更合适的第二个时段。可以改短一点，或告诉我哪天也方便。";
                      } else if (planned == null && replan) {
                        reply.text = "目前没有可替换的空档。可以告诉我“缩短到30分钟”或“改到明天上午九点”，也可以指定要取消的日程。";
                      }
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
              final boolean privateReply = localReply;
              final String error = failure;
              final boolean retryPlan = reply != null && !snapshot.pending.isEmpty();
              main.post(
                  () -> {
                    if (ticket != generation) return;
                    planning = null;
                    busy = false;
                    status = "";
                    if (loaded != null) state = loaded;
                    if (result != null) retryImage = null;
                    if (!localOnly
                        && result != null
                        && memory.document != null
                        && memory.document.once) memory.document = null;
                    if (error != null) {
                      if (result != null) {
                        memory.pending = snapshot.pending;
                        memory.assumptions = result.assumptions;
                        memory.selectedFrom = snapshot.selectedFrom;
                        memory.selectedUntil = snapshot.selectedUntil;
                        if (!privateReply) message(result.text, false);
                      }
                      if (memory.messages.isEmpty()
                          || !error.equals(memory.messages.get(memory.messages.size() - 1).text))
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
                      retryLocalOnly = localOnly || retryPlan;
                      retryCancellation = cancel;
                    } else {
                      memory.pending = snapshot.pending;
                      memory.selectedFrom = snapshot.selectedFrom;
                      memory.selectedUntil = snapshot.selectedUntil;
                      memory.assumptions = result.assumptions;
                      memory.conflict =
                          result.schedule
                              && proposed == null
                              && !memory.pending.isEmpty()
                              && Secretary.missing(memory.pending).isEmpty();
                      if (proposed == null) options.addAll(alternatives);
                      if (!privateReply
                          || memory.messages.isEmpty()
                          || !result.text.equals(
                              memory.messages.get(memory.messages.size() - 1).text))
                        message(result.text, privateReply);
                      batch = proposed;
                      review.clear();
                      reviewError = "";
                      if (batch != null)
                        for (Event e : batch.entries()) review.add(new ScheduleForm.Draft(e));
                      if (batch != null && !review.isEmpty()) {
                        Set<String> notes = new LinkedHashSet<>(result.assumptions);
                        if (review.stream().noneMatch(d -> d.original.origin.projectTask))
                          notes.addAll(batch.notes);
                        if (!notes.isEmpty()) message(String.join("\n", notes), true);
                      }
                    }
                    persist();
                    emit();
                  });
            });
    emit();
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
            Map<String, RainForecast> weather =
                reviewedWeather(edited, approved.forecasts(), approved.originalEdit());
            State committed = reconcile(repo.commitSecretary(approved, edited, weather));
            main.post(
                () -> {
                  state = committed;
                  batch = null;
                  options.clear();
                  cancellationChoices.clear();
                  review.clear();
                  busy = false;
                  status = "";
                  memory.followUp = null;
                  if (!approved.isRecovery()) {
                    memory.pending.clear();
                    memory.conflict = false;
                    memory.document = null;
                    memory.assumptions.clear();
                  }
                  memory.lastSavedAt = Time.now();
                  changes.saved(approved, edited);
                  memory.selectedFrom = memory.selectedUntil = 0;
                  message(
                              approved.isShift()
                                  ? "已调整 " + edited.size() + " 项，相关提醒也已更新。"
                                  : approved.originalEdit() != null
                                      ? "改好了，「"
                                          + edited.get(0).title
                                          + "」现在是 "
                                          + Time.format(edited.get(0).start)
                                          + "。"
                                      : approved.cancellation() != null
                                          ? "已取消「"
                                              + approved.cancellation().title
                                              + "」和对应提醒。"
                                              + (edited.isEmpty() ? "" : "新安排已保存，请在日程查看。")
                                          : approved.isRecovery()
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

  boolean canUndo(long revision) {
    return repo.canUndo(revision);
  }

  void undoSave(long revision) {
    if (busy) return;
    busy = true;
    status = "正在还原日程";
    emit();
    UniPilotApp.WORK.execute(
        () -> {
          try {
            State restored = reconcile(repo.undo(revision));
            main.post(
                () -> {
                  state = restored;
                  changes.reset();
                  memory.lastEventIds.clear();
                  busy = false;
                  status = "";
                  message("已经撤销上次保存，日程和提醒已还原。", true).contextBoundary = true;
                  persist();
                  emit();
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  busy = false;
                  status = "";
                  localMessage("日程有新的变化，没能撤销。请到日程页核对。");
                  refresh();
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
    change(event, done, false);
  }

  private void change(Event event, boolean done, boolean acknowledge) {
    if (busy) return;
    Event due = checkIn();
    boolean completedCheck = done && due != null && event.id.equals(due.id);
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
                  if (acknowledge || completedCheck) localMessage("好，已记下「" + event.title + "」完成了。");
                  else emit();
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
    changes.reset();
    memory.lastEventIds.clear();
    UploadReview.forgetHistory();
    retryCancellation = null;
    skippedStarts.clear();
    memory = new Secretary.Memory();
    retryImage = null;
    picture = null;
    batch = null;
    options.clear();
    cancellationChoices.clear();
    review.clear();
    reviewError = "";
    retryable = false;
    persist();
    emit();
  }
}
