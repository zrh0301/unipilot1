package cn.unipilot.app;

import android.content.Context;
import androidx.room.Room;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import com.google.gson.Gson;
import java.util.*;
import java.util.function.Consumer;

public final class Repository {
  private static Repository instance;
  private final LocalDatabase db;
  private final Vault vault = new Vault();
  private final Gson json = new Gson();
  private State undo;
  private long undoRevision;

  private Repository(Context c) {
    db =
        Room.databaseBuilder(c.getApplicationContext(), LocalDatabase.class, "unipilot.db").build();
  }

  public static synchronized Repository get(Context c) {
    if (instance == null) instance = new Repository(c);
    return instance;
  }

  public synchronized State load() throws Exception {
    LocalDatabase.Row r = db.store().load();
    if (r == null) {
      State s = new State();
      db.store().initialize(new LocalDatabase.Row(0, vault.seal(json.toJson(s), "state")));
      r = db.store().load();
    }
    State s = json.fromJson(vault.open(r.payload, "state"), State.class);
    if (s == null) throw new IllegalStateException("无法读取日程");
    s.revision = r.revision;
    return s;
  }

  public synchronized State save(State s, long expected, boolean operational) throws Exception {
    s.revision = expected + 1;
    if (json.toJson(s).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1000000)
      throw new IllegalStateException("本地原型容量已满，请删除不需要的收件文字后重试");
    if (db.store().save(expected, s.revision, vault.seal(json.toJson(s), "state")) != 1)
      throw new IllegalStateException("数据已变化，请重新操作");
    if (operational && undo != null) undoRevision = s.revision;
    else if (!operational) undo = null;
    return s;
  }

  public synchronized State mutate(long expected, Consumer<State> f) throws Exception {
    State s = load();
    if (s.revision != expected) throw new IllegalStateException("安排已有更新，请重新核对");
    f.accept(s);
    return save(s, expected, false);
  }

  public synchronized State commit(Planner.Preview p, boolean replan) throws Exception {
    State old = load(), next = Planner.commit(old, p, replan, Time.now());
    next = save(next, old.revision, false);
    undo = old.copy();
    undoRevision = next.revision;
    return next;
  }

  public synchronized State commitStudy(StudyPlanner.Plan plan) throws Exception {
    State old = load();
    State next = save(StudyPlanner.commit(old, plan, Time.now()), old.revision, false);
    undo = old.copy();
    undoRevision = next.revision;
    return next;
  }

  public synchronized State commitSecretary(Secretary.Batch batch) throws Exception {
    State old = load();
    State next = save(batch.commit(old, Time.now()), old.revision, false);
    undo = old.copy();
    undoRevision = next.revision;
    return next;
  }

  public synchronized State commitSecretary(
      Secretary.Batch batch, List<Event> edited, Map<String, RainForecast> weather)
      throws Exception {
    State before = load();
    State saved =
        save(batch.commitReviewed(before, edited, weather, Time.now()), before.revision, false);
    undo = before.copy();
    undoRevision = saved.revision;
    return saved;
  }

  public synchronized State editSchedule(Event event, Map<String, RainForecast> weather)
      throws Exception {
    State before = load();
    State saved =
        save(ScheduleEdits.update(before, event, weather, Time.now()), before.revision, false);
    undo = before.copy();
    undoRevision = saved.revision;
    return saved;
  }

  public synchronized State commitTimetable(Timetable.Preview preview, boolean reminders)
      throws Exception {
    State before = load();
    State next = save(preview.commit(before, reminders, Time.now()), before.revision, false);
    undo = before.copy();
    undoRevision = next.revision;
    return next;
  }

  public synchronized boolean canUndo(long revision) {
    return undo != null && undoRevision == revision;
  }

  synchronized State undo(long revision) throws Exception {
    if (!canUndo(revision)) throw new IllegalStateException("这次修改已过期");
    return undo();
  }

  public synchronized State undo() throws Exception {
    State current = load();
    if (!canUndo(current.revision)) throw new IllegalStateException("有后续操作，无法直接撤销");
    State restored = PlanUndo.restore(undo, current, Time.now());
    return save(restored, current.revision, false);
  }
}
