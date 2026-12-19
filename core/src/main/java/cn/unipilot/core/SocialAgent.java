package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.util.*;

/** Suggestions for one owner. No contacts, invitations or calendar exchange. */
public final class SocialAgent {
  private SocialAgent() {}

  public static boolean matches(String s) {
    return s.matches("(?s).*(?:学生会|社团|例会|聚餐|聚会|吃饭|约饭|开会|班会|排练|值班|志愿活动).*");
  }

  public static List<Window> alternatives(State s, StudyPlanner.Request r, long now) {
    List<Window> choices = new ArrayList<>();
    if (r.duration <= 0 || r.duration > 1440 || r.travel < 0 || r.outdoor || !r.steps.isEmpty())
      return choices;
    long start = now + r.lead + 1;
    long until = r.deadline > 0 ? r.deadline : now + 7 * 1440;
    Event context =
        new Event(r.replaceId == null ? "" : r.replaceId, r.title, r.place, 0, 1, r.travel, 0);
    for (Window w :
        ScheduleRules.free(
            s,
            Intervals.clip(
                r.window == null ? s.availability : Collections.singletonList(r.window),
                start,
                until),
            context)) {
      long t = w.start + r.travel;
      while (t + r.duration <= w.end && choices.size() < 3) {
        Window candidate = new Window(t, t + r.duration);
        choices.add(candidate);
        t = candidate.end + r.travel;
      }
      if (choices.size() == 3) break;
    }
    return choices;
  }
}
