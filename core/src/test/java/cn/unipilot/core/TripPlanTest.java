package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import org.junit.Test;

public class TripPlanTest {
  private long at(String time) {
    return Time.parse("2027-05-15 " + time);
  }

  private TripPlan plan() {
    TripPlan p = new TripPlan();
    p.date = "2027-05-15";
    p.first = 810;
    p.last = 840;
    p.duration = 120;
    p.places = new String[] {"科技馆", "美术馆", "海洋馆"};
    p.costs = new int[] {70, 60, 120};
    return p;
  }

  private TripPlan.Profile answers() {
    TripPlan.Profile p = new TripPlan.Profile();
    p.earliest = 780;
    p.latest = 990;
    p.budget = 80;
    p.travel = new int[] {40, 20, 15};
    p.rating = new int[] {2, 1, 1};
    return p;
  }

  @Test
  public void includesBothLegsBudgetEarliestAndReturnDeadline() {
    TripPlan plan = plan();
    State s = new State();
    var p = answers();
    assertEquals("010010", plan.evaluate(p, s, at("09:00")));
    p.latest = 1020;
    assertEquals("010210", plan.evaluate(p, s, at("09:00")));
    s.fixed.add(new Fixed("不应外发", new Window(at("16:25"), at("17:00"))));
    assertEquals("010000", plan.evaluate(p, s, at("09:00")));
    p.latest = 960;
    assertEquals("010000", plan.evaluate(p, s, at("09:00")));
    p.earliest = 810;
    assertEquals("000000", plan.evaluate(p, s, at("09:00")));
    plan.duration = 90;
    assertEquals("000010", plan.evaluate(p, s, at("09:00")));
  }

  @Test
  public void finalConfirmationRechecksAndNeverCreatesDuplicateAlarms() {
    TripPlan plan = plan();
    State s = new State();
    var profile = answers();
    State saved = plan.confirm(s, profile, "outing", 4, at("09:00"));
    assertTrue(s.events.isEmpty());
    assertEquals(1, saved.events.size());
    assertEquals(at("16:20"), saved.events.get(0).end);
    assertEquals(at("13:35"), saved.alarms.get(0).at);
    assertThrows(
        IllegalStateException.class, () -> plan.confirm(saved, profile, "outing", 4, at("09:00")));
    s.fixed.add(new Fixed("临时安排", new Window(at("16:15"), at("17:00"))));
    assertThrows(
        IllegalStateException.class, () -> plan.confirm(s, profile, "outing", 4, at("09:00")));
  }

  @Test
  public void invalidAndPrivateVenuesBlocked() {
    for (String place :
        new String[] {"张三", "上海市幸福路35号", "电话13800001234", "姓名：小红", "a@example.com", "户外骑行", ""}) {
      var p = plan();
      p.places[0] = place;
      assertThrows(place, IllegalArgumentException.class, p::validate);
    }
    var p = plan();
    p.last = Integer.MAX_VALUE;
    assertThrows(IllegalArgumentException.class, p::validate);
  }
}
