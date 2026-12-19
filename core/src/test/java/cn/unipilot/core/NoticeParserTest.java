package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.Test;

public class NoticeParserTest {
  NoticeParser parser = new NoticeParser();

  @Test
  public void explicitCorrectionDoesNotChangeState() {
    State s = Demo.create(LocalDate.of(2027, 1, 6));
    NoticeParser.Draft d = parser.parse(s.inbox.get(0).text, s.events);
    assertEquals("2027-01-06 18:00", d.start);
    assertEquals("2027-01-06 19:00", d.end);
    assertEquals("东区 A201", d.location);
    assertEquals(Integer.valueOf(10), d.buffer);
    assertEquals(1, d.matchingIds.size());
    assertTrue(d.questions.isEmpty());
  }

  @Test
  public void relativeTimeWithoutOriginalTimestampNeedsClarification() {
    NoticeParser.Draft d = parser.parse("明天改到七点", java.util.Arrays.asList());
    assertTrue(d.start.isEmpty());
    assertTrue(d.questions.size() >= 2);
  }

  @Test
  public void sameTitleCannotSelectOriginalAutomatically() {
    Event a = new Event("a", "例会", "东区", 0, 60, 0, 0);
    Event b = a.copy();
    b.id = "b";
    NoticeParser.Draft d = parser.parse("例会改到 19:00 至 20:00", java.util.Arrays.asList(a, b));
    assertEquals(2, d.matchingIds.size());
    assertTrue(d.questions.stream().anyMatch(q -> q.contains("原事项")));
  }

  @Test
  public void conditionalRoleAndAmbiguousCancellationRequireReview() {
    NoticeParser.Draft d = parser.parse("取消原定地点，仅组长交名单", java.util.Arrays.asList());
    assertTrue(d.cancellation);
    assertTrue(d.questions.stream().anyMatch(q -> q.contains("角色")));
    assertTrue(d.questions.stream().anyMatch(q -> q.contains("整场")));
  }

  @Test
  public void invalidDateIsNeverGuessed() {
    NoticeParser.Draft d = parser.parse("2027-02-30 18:00 至 19:00", java.util.Arrays.asList());
    assertTrue(d.start.isEmpty());
    assertTrue(d.questions.stream().anyMatch(q -> q.contains("无效")));
  }
}
