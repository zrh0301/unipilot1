package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;

public final class Demo {
  private Demo() {}

  public static State create(LocalDate day) {
    State s = new State();
    s.fixed.add(new Fixed("课程（合成案例）", new Window(Time.at(day, 15, 0), Time.at(day, 15, 45))));
    Event e =
        new Event(
            "demo-meeting-" + day, "宣传部例会", "西区", Time.at(day, 19, 0), Time.at(day, 20, 0), 10, 10);
    e.evidence = "合成原通知，未经真实 QQ 收取";
    s.events.add(e);
    s.alarms.add(new Alarm(e.id, 1, e.departure()));
    Task t = new Task("demo-paper-" + day, "竞赛写作", Time.at(day, 21, 0), 120);
    t.blocks.add(new Window(Time.at(day, 16, 0), Time.at(day, 18, 0)));
    s.tasks.add(t);
    s.availability.add(new Window(Time.at(day, 20, 0), Time.at(day, 20, 30)));
    s.inbox.add(
        new Inbox(
            "demo-notice-" + day,
            day + " 宣传部例会提前到 18:00 至 19:00，改在东区 A201，提前 10 分钟签到。",
            "合成案例",
            Time.now()));
    return s;
  }
}
