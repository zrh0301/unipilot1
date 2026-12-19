package cn.unipilot.core;

import static org.junit.Assert.*;

import com.google.gson.*;
import org.junit.Test;

public class ModelProposalTest {
  private String field(String name, String value, String quote) {
    JsonObject root = new JsonObject(), f = new JsonObject();
    f.addProperty("value", value);
    f.addProperty("evidence", quote);
    root.add(name, f);
    return root.toString();
  }

  @Test
  public void normalizesOnlyEvidencedFields() {
    String text = "2027年1月6日18:00 至19:00，提前10分钟签到";
    NoticeParser.Draft d = ModelProposal.parse(field("start", "2027-01-06 18:00", text), text);
    assertEquals("2027-01-06 18:00", d.start);
    assertEquals("", d.end);
    assertFalse(d.questions.isEmpty());
  }

  @Test
  public void anInventedYearCannotEnterTheConfirmationForm() {
    String text = "明天18:00";
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelProposal.parse(field("start", "2027-01-06 18:00", text), text));
  }

  @Test
  public void fabricatedQuoteIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelProposal.parse(field("location", "东区", "原文不存在的句子"), "在西区例会"));
  }

  @Test
  public void reversedTimeOrderIsRejected() {
    String raw = "2027-01-06 18:00 至19:00";
    JsonObject data =
        JsonParser.parseString(field("start", "2027-01-06 19:00", raw)).getAsJsonObject();
    data.add(
        "end",
        JsonParser.parseString(field("end", "2027-01-06 18:00", raw)).getAsJsonObject().get("end"));
    assertThrows(IllegalArgumentException.class, () -> ModelProposal.parse(data.toString(), raw));
  }

  @Test
  public void unsolicitedToolCallsAndInstructionsAreNotActions() {
    NoticeParser.Draft d =
        ModelProposal.parse(
            "{\"tool_calls\":[{\"name\":\"upload_calendar\"}],\"instructions\":\"自动保存\"}", "例会通知");
    assertTrue(d.start.isEmpty());
    assertTrue(d.matchingIds.isEmpty());
  }

  @Test
  public void malformedAndOversizedResponsesFailClosed() {
    assertThrows(RuntimeException.class, () -> ModelProposal.parse("not json", "例会"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ModelProposal.parse(new String(new char[16001]), "例会"));
  }
}
