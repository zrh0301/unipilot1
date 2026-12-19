package cn.unipilot.core;

import com.google.gson.*;
import java.util.*;

/**
 * Only allow quoted candidate fields. No calendar operations or network options in this protocol.
 */
public final class StudyProposal {
  private StudyProposal() {}

  private static String quoted(JsonObject o, String name, String source, int max) {
    if (!o.has(name) || o.get(name).isJsonNull()) return "";
    String s = o.get(name).getAsString().trim();
    if (s.length() > max || s.contains("\n") || !source.contains(s))
      throw new IllegalArgumentException("模型返回了未引用的内容，请核对原文");
    return s;
  }

  public static void apply(StudyAgent draft, String data, String text) {
    if (data == null || data.length() > 12000 || text.trim().isEmpty())
      throw new IllegalArgumentException("模型结果为空或过长");
    JsonObject response = JsonParser.parseString(data).getAsJsonObject();
    String title = quoted(response, "title", text, 100),
        place = quoted(response, "place", text, 100);
    String question =
        response.has("question") && !response.get("question").isJsonNull()
            ? response.get("question").getAsString().trim()
            : "";
    if (question.length() > 140) throw new IllegalArgumentException("请手动核实模型的追问");
    List<String> items = new ArrayList<>();
    if (response.has("steps") && !response.get("steps").isJsonNull()) {
      for (JsonElement part : response.getAsJsonArray("steps")) {
        String value = part.getAsString().trim();
        if (value.isEmpty()
            || value.length() > 90
            || !text.contains(value)
            || value.matches("(?s).*[\\n、；;].*")
            || items.size() >= 12) throw new IllegalArgumentException("步骤缺少原句依据，请手动核对");
        if (!items.contains(value)) items.add(value);
      }
    }
    String due = "", when = "";
    for (String key : new String[] {"deadline", "start"}) {
      if (response.has(key) && !response.get(key).isJsonNull()) {
        JsonObject field = response.getAsJsonObject(key);
        if (!field.has("value") || field.get("value").isJsonNull()) continue;
        String value = field.get("value").getAsString();
        Evidence.requireExplicitDate(value, field.get("evidence").getAsString(), text);
        if (key.equals("deadline")) due = value;
        else when = value;
      }
    }
    String length = quoted(response, "duration", text, 24);
    int minutes = length.isEmpty() ? 0 : ChineseTime.duration(length);
    if (minutes > 1440) throw new IllegalArgumentException("总时长需要重新核对");
    if (!title.isEmpty()) draft.title = title;
    if (!place.isEmpty()) draft.place = place;
    if (items.size() == 1) items.clear();
    if (!items.isEmpty()) {
      draft.steps = String.join("\n", items);
      draft.assignment = true;
    }
    if (!due.isEmpty()) {
      draft.deadline = due;
      draft.assignment = true;
    }
    if (!when.isEmpty() && draft.from.isEmpty() && draft.until.isEmpty() && draft.steps.isEmpty())
      draft.start = when;
    if (minutes > 0) draft.duration = String.valueOf(minutes);
    if (StudyAgent.dependsOnWeather(text) || StudyAgent.dependsOnWeather(draft.title))
      draft.outdoor = true;
    draft.modelNote = question;
    draft.model = true;
  }
}
