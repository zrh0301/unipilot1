package cn.unipilot.app;

import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Secretary.*;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.util.*;

/** Only explicit local actions select a calendar entry. Never send choices or undo history. */
final class ChatChanges {
  private final SecretaryController c;
  private final Deque<Snapshot> history = new ArrayDeque<>();
  final Map<String, Runnable> choices = new LinkedHashMap<>();
  private String focus = "";
  private long savedRevision = -1;
  private String savedSummary = "";
  String feedback = "";

  ChatChanges(SecretaryController c) {
    this.c = c;
  }

  private static final class Snapshot {
    final List<Item> items;
    final List<String> assumptions;
    final long from, until;
    final Event cancel;
    final String focus;

    Snapshot(SecretaryController c, String focus) {
      Gson gson = new Gson();
      items =
          gson.fromJson(gson.toJson(c.memory.pending), new TypeToken<List<Item>>() {}.getType());
      assumptions = new ArrayList<>(c.memory.assumptions);
      from = c.memory.selectedFrom;
      until = c.memory.selectedUntil;
      cancel = c.batch == null ? null : c.batch.cancellation();
      this.focus = focus;
    }
  }

  void reset() {
    history.clear();
    choices.clear();
    focus = feedback = "";
    savedRevision = -1;
    savedSummary = "";
  }

  void saved(Batch plan, List<Event> edited) {
    reset();
    c.memory.lastEventIds.clear();
    for (Event e : edited)
      if (e.origin == null || !e.origin.projectTask) c.memory.lastEventIds.add(e.id);
    if (plan.isRecovery()) return;
    savedRevision = c.state.revision;
    List<String> changes = new ArrayList<>();
    if (plan.cancellation() != null) changes.add("取消了「" + plan.cancellation().title + "」");
    for (Event e : edited)
      changes.add(
          (plan.originalEdit() != null || plan.isShift() ? "调整" : "添加")
              + "「"
              + e.title
              + "」 "
              + Time.format(e.start));
    savedSummary = String.join("\n", changes);
  }

  void choose(String label) {
    if (c.busy) return;
    Runnable action = choices.get(label);
    if (action == null) return;
    choices.clear();
    if (c.memory.messages.isEmpty()
        || !"user".equals(c.memory.messages.get(c.memory.messages.size() - 1).role))
      c.memory.messages.add(new Message("user", label, true));
    action.run();
  }

  void dismiss() {
    if (c.busy) return;
    choices.clear();
    c.localMessage("好，保持原样。");
  }

  boolean handle(String text, Message turn) {
    if (!choices.isEmpty()) {
      if (text.matches("(先不改|取消|算了|不撤销)[。！!]*")) {
        turn.localOnly = true;
        dismiss();
        return true;
      }
      if (text.matches("(?:选|就选)?第[一二三四五六七八九十123456789]个[吧。！!]*")) {
        turn.localOnly = true;
        int n = ChineseTime.number(text.substring(text.indexOf("第") + 1, text.indexOf("个")));
        if (n <= choices.size()) choose(new ArrayList<>(choices.keySet()).get(n - 1));
        else c.localMessage("请点选下面的一项。");
        return true;
      }
      List<String> selected = new ArrayList<>();
      for (String label : choices.keySet())
        if (label.replace(" ", "").equals(text.replace(" ", ""))
            || text.length() >= 2 && label.contains("「") && label.contains(text))
          selected.add(label);
      if (selected.size() == 1) {
        turn.localOnly = true;
        choose(selected.get(0));
        return true;
      }
      if (text.matches("(确认|好|可以|行|就这样|保存|确定|好的)[吧。！!]*")) {
        turn.localOnly = true;
        c.localMessage("还需要你点选一个选项，日程暂时没变。");
        return true;
      }
      choices.clear();
    }
    boolean editing = c.batch != null && c.batch.originalEdit() != null;
    boolean cancelling = c.batch != null && c.batch.cancellation() != null;
    if ((editing || cancelling) && text.matches("(取消|算了|保留原日程|别删了|不删了|先不改|不改了)[。！!]*")) {
      turn.localOnly = true;
      c.keepCalendar();
      return true;
    }
    if (Correction.undo(text)) {
      turn.localOnly = true;
      if (editing) c.keepCalendar();
      else if (!history.isEmpty()) {
        Snapshot last = history.removeLast();
        c.memory.pending = last.items;
        c.memory.assumptions = last.assumptions;
        c.memory.selectedFrom = last.from;
        c.memory.selectedUntil = last.until;
        focus = last.focus;
        turn.contextBoundary = true;
        feedback = "已撤销上一步，恢复了刚才的草稿。";
        c.request(true, false, last.cancel);
      } else if (c.batch == null
          && c.memory.pending.isEmpty()
          && savedRevision == c.state.revision
          && c.canUndo(savedRevision)) {
        final long revision = savedRevision;
        choices.put("确认撤销这次保存", () -> c.undoSave(revision));
        c.localMessage("上次保存的变更如下，撤销会一起还原日程和提醒。\n" + savedSummary);
      } else c.localMessage("当前没有能直接撤销的这一步。日程没有变化。");
      return true;
    }
    String cancel = Replanning.cancelTitle(text);
    if (!cancel.isEmpty()
        && !text.startsWith("优先")
        && !text.startsWith("先")
        && !c.memory.pending.isEmpty()) {
      Correction drop = Correction.drop(cancel);
      if (c.memory.pending.stream().anyMatch(i -> drop.matches(i.title))) {
        turn.localOnly = true;
        resolve(drop);
        return true;
      }
    }
    Correction change = Correction.parse(text);
    if (change == null) return false;
    if (change.remove && c.memory.pending.isEmpty() && !editing && change.target.isEmpty())
      return false;
    turn.localOnly = true;
    c.retryable = false;
    if (editing && change.remove && change.target.isEmpty()) {
      c.keepCalendar();
      return true;
    }
    if (change.needsDelay()) {
      for (int amount : new int[] {15, 30, 60})
        choices.put(amount + " 分钟", () -> resolve(change.minutes(amount)));
      c.localMessage("想挪多久？");
    } else resolve(change);
    return true;
  }

  private void resolve(Correction change) {
    if (!c.memory.pending.isEmpty()) {
      if (!c.captureDraft()) return;
      List<Item> matched = new ArrayList<>();
      for (Item i : c.memory.pending) if (change.matches(i.title)) matched.add(i);
      if (change.target.isEmpty()
          && matched.size() > 1
          && !focus.isEmpty()
          && matched.stream().anyMatch(i -> i.id.equals(focus)))
        matched.removeIf(i -> !i.id.equals(focus));
      matched.sort(Comparator.comparing(i -> i.start));
      for (Item i : matched)
        choices.put(
            (choices.size() + 1) + " · 「" + i.title + "」 " + i.start, () -> revise(i, change));
    } else {
      Event editing = c.batch == null ? null : c.batch.originalEdit();
      List<Event> matched = new ArrayList<>();
      for (Event e : c.state.events) {
        if (!e.active() || e.end <= Time.now() || !change.matches(e.title)) continue;
        if (editing != null && !e.id.equals(editing.id)) continue;
        if (change.target.isEmpty()
            && editing == null
            && (!c.memory.lastEventIds.contains(e.id) || Time.now() - c.memory.lastSavedAt > 30))
          continue;
        matched.add(e.copy());
      }
      matched.sort(Comparator.comparingLong(e -> e.start));
      for (Event e : matched)
        choices.put(
            (choices.size() + 1) + " · 「" + e.title + "」 " + Time.format(e.start),
            () -> editSaved(e, change));
    }
    if (choices.size() == 1) {
      Runnable only = choices.values().iterator().next();
      choices.clear();
      only.run();
    } else if (choices.isEmpty()) c.localMessage("我还没对上要改的事项。请带上名称再说一次，比如“读论文推迟半小时”。");
    else c.localMessage("你说的是哪一项？其他安排我会保留。");
  }

  private void revise(Item item, Correction change) {
    Item changed;
    try {
      changed = change.remove ? null : change.apply(item, Time.now());
    } catch (IllegalArgumentException ex) {
      c.localMessage(ex.getMessage());
      return;
    }
    Snapshot previous = new Snapshot(c, focus);
    if (history.size() >= 10) history.removeFirst();
    history.addLast(previous);
    c.memory.assumptions.clear();
    c.memory.messages.get(c.memory.messages.size() - 1).contextBoundary = true;
    if (change.remove) {
      c.memory.pending.remove(item);
      focus = c.memory.pending.size() == 1 ? c.memory.pending.get(0).id : "";
      feedback = "先把「" + item.title + "」从草稿中拿掉了。";
      if (c.memory.pending.isEmpty()) {
        c.discardProposal();
        c.memory.document = null;
        c.memory.conflict = false;
        c.localMessage(feedback + "已保存的日程没变。");
        feedback = "";
        return;
      }
    } else {
      c.memory.pending.set(c.memory.pending.indexOf(item), changed);
      focus = item.id;
      feedback =
          "「"
              + item.title
              + "」"
              + (changed.minutes != item.minutes ? "改成 " + changed.minutes + " 分钟了。" : "换了时间。")
              + (c.memory.pending.size() > 1 ? "其他安排保留。" : "");
      if (c.selected() != null) {
        long start = changed.start.isEmpty() ? 0 : Time.parse(changed.start);
        if (start == 0
            || start - changed.travel < c.memory.selectedFrom
            || start + changed.minutes > c.memory.selectedUntil)
          c.memory.selectedFrom = c.memory.selectedUntil = 0;
      }
    }
    c.request(true, false, previous.cancel);
  }

  static void copyFields(Item task, Event e) {
    task.title = e.title;
    task.place = e.location == null ? "" : e.location;
    task.minutes = (int) (e.end - e.start);
    task.date = Time.format(e.start).substring(0, 10);
    task.start = Time.format(e.start);
    task.from = task.until = "";
    if (e.origin != null) {
      task.lead = e.origin.lead;
      task.leadSpecified = true;
      task.deadline = e.origin.deadline == 0 ? "" : Time.format(e.origin.deadline);
    }
  }

  private void editSaved(Event event, Correction change) {
    if (ScheduleRules.course(event)
        || event.origin != null
            && (event.origin.projectTask || "多人出行".equals(event.origin.source))) {
      c.localMessage("课程、分日任务和同行安排请在对应详情里调整。我保留了原日程。");
      return;
    }
    if (change.remove) {
      c.cancelAndPlan(event);
      return;
    }
    try {
      Event proposed =
          c.batch != null && c.batch.originalEdit() != null ? c.review.get(0).read() : event.copy();
      Item original = new Item();
      copyFields(original, proposed);
      Item revised = change.apply(original, Time.now());
      if (revised.start.isEmpty()) {
        suggestTimes(proposed, revised);
        return;
      }
      proposed.start = Time.parse(revised.start);
      proposed.end = proposed.start + revised.minutes;
      preview(proposed);
    } catch (IllegalArgumentException | IllegalStateException ex) {
      c.localMessage("还没改动原日程。" + ex.getMessage());
    }
  }

  private void suggestTimes(Event original, Item item) {
    long from = Time.parse(item.from), until = Time.parse(item.until);
    if (!item.deadline.isEmpty()) until = Math.min(until, Time.parse(item.deadline));
    long now = Time.now();
    if (from < until) {
      List<Window> available =
          ScheduleRules.free(c.state, Collections.singletonList(new Window(from, until)), original);
      for (Window gap : available) {
        long earliest =
            Math.max(
                gap.start + original.travelMinutes, now + item.lead + original.travelMinutes + 1);
        for (long t = Math.floorDiv(earliest + 4, 5) * 5;
            t + item.minutes <= gap.end && choices.size() < 3;
            t += 30) {
          if (t == original.start) continue;
          Event option = original.copy();
          option.start = t;
          option.end = t + item.minutes;
          choices.put(Time.format(t) + " – " + Time.clock(option.end), () -> preview(option));
        }
      }
    }
    if (choices.isEmpty()) c.localMessage("这个时段没有足够的空档，原安排先保留。想换到哪天？");
    else
      c.localMessage(
          "「"
              + original.title
              + "」可以放在这些空档，你想选哪个？"
              + (original.origin != null && original.origin.weather ? "确认时还会核对天气。" : ""));
  }

  private void preview(Event proposed) {
    try {
      Batch edited = Secretary.previewEdit(c.state, proposed, Time.now());
      c.discardProposal();
      c.batch = edited;
      c.review.add(new ScheduleForm.Draft(proposed));
      c.localMessage("我把改动列在下面。确认后会替换原来的时间，提醒也会一起更新。");
    } catch (IllegalArgumentException | IllegalStateException ex) {
      c.localMessage("还没改动原日程。" + ex.getMessage());
    }
  }
}
