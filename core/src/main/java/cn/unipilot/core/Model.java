package cn.unipilot.core;

import java.util.*;

public final class Model {
  public static final int DEFAULT_LEAD = 5;

  private Model() {}

  public static final class Window {
    public long start, end;

    public Window(long s, long e) {
      if (e <= s) throw new IllegalArgumentException("结束时间必须晚于开始时间");
      start = s;
      end = e;
    }

    public Window copy() {
      return new Window(start, end);
    }

    public long minutes() {
      return end - start;
    }

    public boolean overlaps(Window w) {
      return start < w.end && w.start < end;
    }

    public String toString() {
      return Time.format(start) + " 至 " + Time.format(end);
    }

    public boolean equals(Object o) {
      return o instanceof Window && start == ((Window) o).start && end == ((Window) o).end;
    }

    public int hashCode() {
      return Objects.hash(start, end);
    }
  }

  public static final class Fixed {
    public String title;
    public Window window;
    public String source;
    public long confirmed;

    public Fixed(String t, Window w) {
      title = t;
      window = w;
    }

    public Fixed copy() {
      Fixed copy = new Fixed(title, window.copy());
      copy.source = source;
      copy.confirmed = confirmed;
      return copy;
    }
  }

  /**
   * Only the selected result and its provenance survive confirmation. Raw files and transcripts
   * stay out.
   */
  public static final class Origin {
    public String source, agent, group, project, city, scope, summary;
    public long collected, confirmed, deadline, forecastAt;
    public int order, total, lead;
    // Null identifies older records whose lead was measured from departure.
    public Boolean beforeStart;
    public boolean usedModel, weather, refreshWeather, projectTask, exam;
    public double latitude, longitude;

    public Origin copy() {
      Origin c = new Origin();
      c.source = source;
      c.agent = agent;
      c.group = group;
      c.project = project;
      c.city = city;
      c.scope = scope;
      c.summary = summary;
      c.collected = collected;
      c.confirmed = confirmed;
      c.deadline = deadline;
      c.forecastAt = forecastAt;
      c.order = order;
      c.total = total;
      c.lead = lead;
      c.beforeStart = beforeStart;
      c.projectTask = projectTask;
      c.exam = exam;
      c.usedModel = usedModel;
      c.weather = weather;
      c.refreshWeather = refreshWeather;
      c.latitude = latitude;
      c.longitude = longitude;
      return c;
    }
  }

  public static final class Event {
    public String id, title, location, evidence = "";
    public long start, end, version = 1;
    public int travelMinutes, bufferMinutes;
    public boolean cancelled, done;
    public Origin origin;

    public long reminderAt() {
      if (origin == null) return departure();
      return (Boolean.TRUE.equals(origin.beforeStart) ? start : departure()) - origin.lead;
    }

    public boolean active() {
      return !cancelled && !done;
    }

    public Event(String i, String t, String l, long s, long e, int travel, int buffer) {
      id = i;
      title = t;
      location = l;
      start = s;
      end = e;
      travelMinutes = travel;
      bufferMinutes = buffer;
    }

    public long departure() {
      return start - travelMinutes - bufferMinutes;
    }

    public Window occupied() {
      return new Window(departure(), end);
    }

    public Event copy() {
      Event e = new Event(id, title, location, start, end, travelMinutes, bufferMinutes);
      e.version = version;
      e.cancelled = cancelled;
      e.done = done;
      e.origin = origin == null ? null : origin.copy();
      e.evidence = evidence;
      return e;
    }

    public void validate() {
      if (id == null
          || id.trim().isEmpty()
          || title == null
          || title.trim().isEmpty()
          || title.length() > 200) throw new IllegalArgumentException("请填写事项名称");
      if (end <= start || end - start > 7 * 1440) throw new IllegalArgumentException("活动时间范围不正确");
      if (travelMinutes < 0 || bufferMinutes < 0 || travelMinutes > 360 || bufferMinutes > 180)
        throw new IllegalArgumentException("步行时间须在 0 至 360 分钟，提前到场须在 0 至 180 分钟");
    }
  }

  public static final class Task {
    public String id, title;
    public long deadline;
    public int remainingMinutes;
    public boolean completed;
    public List<Window> blocks = new ArrayList<>();

    public Task(String i, String t, long d, int r) {
      id = i;
      title = t;
      deadline = d;
      remainingMinutes = r;
    }

    public Task copy() {
      Task t = new Task(id, title, deadline, remainingMinutes);
      t.completed = completed;
      for (Window w : blocks) t.blocks.add(w.copy());
      return t;
    }

    public Event blockReminder(Window w) {
      Event e = new Event("block-" + id + "-" + w.start, title, "", w.start, w.end, 0, 0);
      e.origin = new Origin();
      e.origin.lead = DEFAULT_LEAD;
      e.origin.beforeStart = true;
      return e;
    }
  }

  public static final class Inbox {
    public String id, text, source, state = "待处理";
    public long receivedMinute;
    public String note = "";
    public boolean suggested;
    public List<String> scheduled = new ArrayList<>();

    private Inbox() {} // Keep defaults when opening inbox entries from older installations.

    public Inbox(String i, String t, String s, long at) {
      id = i;
      text = t;
      source = s;
      receivedMinute = at;
    }

    public Inbox copy() {
      Inbox i = new Inbox(id, text, source, receivedMinute);
      i.state = state;
      i.note = note;
      i.suggested = suggested;
      i.scheduled.addAll(scheduled);
      return i;
    }
  }

  public static final class Alarm {
    public String eventId, status = "待调度";
    public long version, at, submittedMinute, confirmedMinute;
    // Preserve the planned minute even after the user requests a five-minute delay.
    public long snoozeMillis;
    public int notificationId;
    public String deliveryNote;

    public long dueMillis() {
      return snoozeMillis > 0 ? snoozeMillis : at * 60000;
    }

    public Alarm(String i, long v, long a) {
      eventId = i;
      version = v;
      at = a;
    }

    public String key() {
      return eventId + "/" + version;
    }

    public Alarm copy() {
      Alarm a = new Alarm(eventId, version, at);
      a.status = status;
      a.submittedMinute = submittedMinute;
      a.confirmedMinute = confirmedMinute;
      a.snoozeMillis = snoozeMillis;
      a.notificationId = notificationId;
      a.deliveryNote = deliveryNote;
      return a;
    }
  }

  public static final class Audit {
    public String message;
    public long at;

    public Audit(String m, long t) {
      message = m;
      at = t;
    }

    public Audit copy() {
      return new Audit(message, at);
    }
  }

  public static final class State {
    public long revision;
    public List<Event> events = new ArrayList<>();
    public List<Task> tasks = new ArrayList<>();
    public List<Fixed> fixed = new ArrayList<>();
    public List<Window> availability = new ArrayList<>();
    public List<Inbox> inbox = new ArrayList<>();
    public List<Alarm> alarms = new ArrayList<>();
    public List<Audit> audit = new ArrayList<>();

    public Event event(String id) {
      for (Event e : events) if (e.id.equals(id)) return e;
      return null;
    }

    public Event reminderEvent(String id) {
      Event e = event(id);
      if (e != null || id == null || !id.startsWith("block-")) return e;
      for (Task t : tasks)
        if (!t.completed)
          for (Window w : t.blocks) {
            Event block = t.blockReminder(w);
            if (block.id.equals(id)) return block;
          }
      return null;
    }

    public Task task(String id) {
      for (Task t : tasks) if (t.id.equals(id)) return t;
      return null;
    }

    public State copy() {
      State s = new State();
      s.revision = revision;
      for (Event e : events) s.events.add(e.copy());
      for (Task t : tasks) s.tasks.add(t.copy());
      for (Fixed f : fixed) s.fixed.add(f.copy());
      for (Window w : availability) s.availability.add(w.copy());
      for (Inbox i : inbox) s.inbox.add(i.copy());
      for (Alarm a : alarms) s.alarms.add(a.copy());
      for (Audit a : audit) s.audit.add(a.copy());
      return s;
    }

    public void log(String message, long now) {
      audit.add(new Audit(message, now));
      if (audit.size() > 100) audit.remove(0);
    }
  }
}
