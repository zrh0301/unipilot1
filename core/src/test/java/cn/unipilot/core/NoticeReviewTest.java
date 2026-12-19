package cn.unipilot.core;

import static org.junit.Assert.*;

import cn.unipilot.core.Model.*;
import com.google.gson.JsonObject;
import java.time.*;
import java.util.*;
import org.junit.Test;

public class NoticeReviewTest {
  private final State state = Demo.create(LocalDate.of(2027, 1, 6));

  private NoticeParser.Draft read(String text) {
    return new NoticeParser().parse(text, state.events);
  }

  @Test
  public void unambiguousCorrectionSuggestsJustItsOwnOccurrence() {
    assertEquals(
        state.events.get(0).id, read(state.inbox.get(0).text).suggestedTarget(state.events));
  }

  @Test
  public void repeatedTitlesAndChangingTheDateNeedSelection() {
    assertNull(read("2027-01-07 宣传部例会改在东区").suggestedTarget(state.events));
    Event second = state.events.get(0).copy();
    second.id = "第二场";
    state.events.add(second);
    assertNull(read(state.inbox.get(0).text).suggestedTarget(state.events));
  }

  @Test
  public void anAnnouncementIsNotAutomaticallyAnEdit() {
    assertNull(read("2027-01-06 宣传部例会 18:00~19:00").suggestedTarget(state.events));
  }

  @Test
  public void mixedAbsoluteAndRelativeDatesRequireReview() {
    for (String msg :
        List.of(
            "2027-01-06 的例会改到2027-01-07 18:00至19:00",
            "2027年1月6日的例会改到明天 18:00至19:00",
            "宣传部例会明晚改到七点",
            "1月7日 18:00至19:00",
            "2027-02-29 18:00至19:00",
            "2027-01-06 19:00至18:00",
            "2027-01-06 从18:00改到19:00",
            "2027-01-06 18:00签到，19:00集合")) {
      NoticeParser.Draft d = read(msg);
      assertTrue(msg, d.needsTime);
      assertTrue(msg, d.start.isEmpty() && d.end.isEmpty());
    }
  }

  @Test
  public void changeInLocationDoesNotSupplyImaginaryTimes() {
    NoticeParser.Draft d = read("宣传部例会改在东区 A201，原时间不变");
    assertEquals("东区 A201", d.location);
    assertFalse(d.needsTime);
    assertNull(d.suggestedTarget(state.events));
  }

  @Test
  public void cancellationMentionDoesNotIdentifyAnEvent() {
    NoticeParser.Draft d = read("2027-01-06 取消原定地点，宣传部例会改在东区");
    assertTrue(d.cancellation);
    assertNull(d.suggestedTarget(state.events));
  }

  @Test
  public void extractsLocationAfterUnrelatedTime() {
    NoticeParser.Draft d = read("2027年1月6日例会改到18：00—19：00，地点：东区 A201");
    assertEquals("东区 A201", d.location);
    assertEquals("2027-01-06 18:00", d.start);
    assertEquals("", read("例会改到七点").location);
  }

  private void reject(String key, String value, String quote) {
    JsonObject data = new JsonObject(), field = new JsonObject();
    field.addProperty("value", value);
    field.addProperty("evidence", quote);
    data.add(key, field);
    assertThrows(IllegalArgumentException.class, () -> ModelProposal.parse(data.toString(), quote));
  }

  @Test
  public void realQuoteCannotJustifyADifferentValue() {
    reject("location", "东区", "地点为西区");
    reject("start", "2027-01-06 17:00", "2027-01-06 18:00");
    reject("end", "2027-01-06 07:00", "2027-01-06 17:00");
    reject("buffer", "20", "提前10分钟签到，步行20分钟");
  }

  @Test
  public void changedDateMustNotSilentlyRetainOldHours() {
    Event old = state.events.get(0);
    NoticeParser.Draft dateOnly = read("宣传部例会改至2027-01-08");
    assertTrue(dateOnly.needsTime);
    assertFalse(dateOnly.canReuseTime(old));
    assertFalse(read("2027年1月9日宣传部例会改在东区").canReuseTime(old));
    assertTrue(read("2027年1月6日宣传部例会改在东区").canReuseTime(old));
    assertTrue(read("宣传部例会改在东区，时间不变").canReuseTime(old));
  }
}
