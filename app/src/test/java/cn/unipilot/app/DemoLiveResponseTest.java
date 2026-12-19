package cn.unipilot.app;

import static org.junit.Assert.*;

import cn.unipilot.core.*;
import org.junit.Test;

/** Captured response to a synthetic request. No live requests or credentials in tests. */
public class DemoLiveResponseTest {
  @Test
  public void liveProviderResponseWorksWithLocalRelativeDateAndFollowUp() {
    String source = "明晚跑步半小时，我还没说城市。";
    StudyAgent draft = new StudyAgent();
    Model.State state = new Model.State();
    draft.reply(source, true, state, Time.parse("2026-12-16 14:00"));
    String response =
        "{\n"
            + "  \"title\": \"跑步\",\n"
            + "  \"duration\": \"半小时\",\n"
            + "  \"steps\": [\n"
            + "    \"跑步\"\n"
            + "  ],\n"
            + "  \"deadline\": {\n"
            + "    \"value\": null,\n"
            + "    \"evidence\": \"明晚跑步半小时\"\n"
            + "  },\n"
            + "  \"question\": \"请问您所在的城市是哪里？\"\n"
            + "}";
    String json =
        response
            .trim()
            .replaceFirst("^" + "```" + "(?:json)?\\s*", "")
            .replaceFirst("\\s*" + "```" + "$", "");
    StudyProposal.apply(draft, json, source);
    assertEquals("30", draft.duration);
    assertTrue(draft.outdoor);
    assertEquals(StudyAgent.Need.CITY, draft.need(state));
    assertTrue(state.events.isEmpty());
    draft.reply("北京", true, state, Time.parse("2026-12-16 14:00"));
    StudyPlanner.Request request = draft.asRequest(state);
    assertEquals("北京", request.city);
    assertEquals(Time.parse("2026-12-17 18:00"), request.window.start);
  }
}
