package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import org.junit.Test;

public class ChangeSummaryTest {
  final LocalDate day = LocalDate.of(2027, 1, 6);
  final State state = Demo.create(day);

  long at(int hour, int minute) {
    return Time.at(day, hour, minute);
  }

  Planner.Preview preview() {
    Event revised = state.events.get(0).copy();
    revised.start = at(18, 0);
    revised.end = at(19, 0);
    revised.travelMinutes = 20;
    revised.location = "东区 A201";
    return Planner.preview(state, new Planner.Change(revised, state.revision, null), at(14, 45));
  }

  @Test
  public void previewNamesBothRemindersAndTheAffectedWork() {
    String summary = ChangeSummary.describe(preview());
    for (String part :
        new String[] {
          "西区", "东区 A201", "18:40", "17:30", "20:00", "20:30", "竞赛写作 被挤占 30 分钟", "只更新活动"
        }) assertTrue(part, summary.contains(part));
  }

  @Test
  public void unresolvedGapsPersistEvenAfterActivityIsSaved() {
    State declined = Planner.commit(state, preview(), false, at(14, 45));
    assertTrue(
        ChangeSummary.outstanding(declined.tasks.get(0), declined, at(14, 45)).contains("30 分钟"));
    State accepted = Planner.commit(state, preview(), true, at(14, 45));
    assertEquals("", ChangeSummary.outstanding(accepted.tasks.get(0), accepted, at(14, 45)));
    state.availability.get(0).end = at(20, 15);
    State partial = Planner.commit(state, preview(), true, at(14, 45));
    assertTrue(
        ChangeSummary.outstanding(partial.tasks.get(0), partial, at(14, 45)).contains("15 分钟"));
  }

  @Test
  public void pastWorkRequiresProgressInsteadOfFabricatedCompletedMinutes() {
    assertTrue(ChangeSummary.outstanding(state.tasks.get(0), state, at(17, 30)).contains("剩余工时"));
    assertTrue(ChangeSummary.outstanding(state.tasks.get(0), state, at(21, 0)).contains("截止时间已过"));
  }
}
