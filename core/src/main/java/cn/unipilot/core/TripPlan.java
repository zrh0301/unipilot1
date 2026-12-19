package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;

/** Only the shared plan is encrypted for the group. Never serialize a Profile into a request. */
public final class TripPlan {
  public String date;
  public int first, last, duration; // minute of day, inclusive range of meeting times
  public String[] places;
  public int[] costs;

  public void validate() {
    LocalDate.parse(date);
    if (first < 0
        || last < first
        || duration < 15
        || duration > 480
        || last + (long) duration > 1440
        || (last - first) % 30 != 0
        || last - first > 720)
      throw new IllegalArgumentException("请选同日集合时间，间隔为半小时，活动 15–480 分钟，当天结束");
    if (places == null
        || places.length < 1
        || places.length > 3
        || costs == null
        || costs.length != places.length)
      throw new IllegalArgumentException("请填写 1 至 3 个公共地点和人均费用");
    for (int i = 0; i < places.length; i++) {
      String p = places[i];
      if (p == null
          || p.trim().isEmpty()
          || p.length() > 48
          || p.contains("【")
          || !p.matches("[\\p{IsHan}a-zA-Z0-9 ·（）()\\-]+")
          || !PrivacyFilter.mask(p).equals(p)
          || costs[i] < 0
          || costs[i] > 10000)
        throw new IllegalArgumentException("请只写公共场馆名，不含姓名、电话、门牌或个人标识。费用为 0–10000 元");
      if (StudyAgent.dependsOnWeather(p))
        throw new IllegalArgumentException("同行暂不支持需查天气的活动，请填写公共场馆名");
    }
  }

  public int size() {
    return places.length * (1 + (last - first) / 30);
  }

  public int place(int index) {
    if (index < 0 || index >= size()) throw new IllegalArgumentException("候选不存在");
    return index % places.length;
  }

  public long start(int index) {
    place(index);
    return Time.at(LocalDate.parse(date), 0, 0) + first + 30 * (index / places.length);
  }

  public String description(int i) {
    int p = place(i);
    return Time.clock(start(i))
        + "–"
        + Time.clock(start(i) + duration)
        + "  "
        + places[p]
        + " · 约 "
        + costs[p]
        + " 元";
  }

  /** Stays on the owner's device. Ratings: 0 veto, 1 acceptable, 2 preferred. */
  public static final class Profile {
    public int earliest, latest, budget;
    public int[] rating, travel;

    public void validate(TripPlan plan) {
      if (earliest < 0
          || latest > 1440
          || latest <= earliest
          || budget < 0
          || budget > 10000
          || rating == null
          || travel == null
          || rating.length != plan.places.length
          || travel.length != rating.length) throw new IllegalArgumentException("请核对可用时间、预算和路程");
      for (int i = 0; i < rating.length; i++) {
        if (rating[i] < 0 || rating[i] > 2 || travel[i] < 0 || travel[i] > 180)
          throw new IllegalArgumentException("请选择每个地点的偏好和单程用时（0–180 分钟）");
      }
    }
  }

  /** The public activity ends before this local reservation, which includes the trip home. */
  public Event reservation(String id, int i, Profile profile) {
    int p = place(i);
    int leg = profile.travel[p];
    long at = start(i);
    Event e =
        new Event(
            id,
            "同行 · " + places[p] + "（" + Time.clock(at + duration) + " 解散，含返程）",
            places[p],
            at,
            at + duration + leg,
            leg,
            0);
    e.origin = new Origin();
    e.origin.source = "多人出行";
    e.origin.agent = "同行";
    e.origin.beforeStart = false;
    e.origin.lead = Model.DEFAULT_LEAD;
    e.origin.summary =
        "集合 "
            + Time.clock(at)
            + " · 解散 "
            + Time.clock(at + duration)
            + " · 预计返回 "
            + Time.clock(e.end);
    return e;
  }

  public String evaluate(Profile profile, State local, long now) {
    validate();
    profile.validate(this);
    StringBuilder result = new StringBuilder();
    long base = Time.at(LocalDate.parse(date), 0, 0);
    for (int i = 0; i < size(); i++) {
      int p = place(i);
      Event e = reservation("", i, profile);
      boolean ok =
          costs[p] <= profile.budget
              && e.departure() >= base + profile.earliest
              && e.end <= base + profile.latest
              && e.reminderAt() > now
              && ScheduleRules.conflict(local, e).isEmpty();
      result.append(ok ? profile.rating[p] : 0);
    }
    return result.toString();
  }

  public State confirm(State current, Profile profile, String id, int index, long now) {
    if (current.event(id) != null) throw new IllegalStateException("本机已处理过这份行程");
    if (evaluate(profile, current, now).charAt(index) == '0')
      throw new IllegalStateException("本机时间或条件有变化，未保存，请核对日程");
    List<Event> events = Collections.singletonList(reservation(id, index, profile));
    return ScheduleEdits.confirm(
        current, current.revision, events, events, Collections.emptyMap(), now);
  }
}
