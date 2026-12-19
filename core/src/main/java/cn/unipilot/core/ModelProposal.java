package cn.unipilot.core;

import com.google.gson.*;

/** Validates untrusted model output before the UI can use it as a proposal. */
public final class ModelProposal {
  private ModelProposal() {}

  public static NoticeParser.Draft parse(String json, String approvedText) {
    if (json == null
        || json.length() > 16000
        || approvedText == null
        || approvedText.trim().isEmpty()
        || approvedText.length() > 12000) throw new IllegalArgumentException("模型输入或输出长度不正确，请手工核对");
    JsonObject fields = JsonParser.parseString(json).getAsJsonObject();
    NoticeParser.Draft d = new NoticeParser.Draft();
    d.start = field(fields, "start", approvedText);
    d.end = field(fields, "end", approvedText);
    d.location = field(fields, "location", approvedText);
    if (!d.start.isEmpty() && !d.end.isEmpty() && Time.parse(d.end) <= Time.parse(d.start))
      throw new IllegalArgumentException("模型时间顺序不正确，请手工核对");
    String buffer = field(fields, "buffer", approvedText);
    if (!buffer.isEmpty()) {
      int minutes = Integer.parseInt(buffer);
      if (minutes < 0 || minutes > 180) throw new IllegalArgumentException("提前时间需要手工核对");
      d.buffer = minutes;
    }
    if (fields.has("questions")) {
      for (JsonElement q : fields.getAsJsonArray("questions")) {
        if (d.questions.size() < 12) {
          String text = q.getAsString();
          d.questions.add(text.substring(0, Math.min(text.length(), 200)));
        }
      }
    }
    d.questions.add("以上为模型候选，请逐项对照原句并核对本人角色。未经确认不会保存。");
    return d;
  }

  private static String field(JsonObject data, String name, String source) {
    if (!data.has(name) || data.get(name).isJsonNull()) return "";
    JsonObject item = data.getAsJsonObject(name);
    String value = item.get("value").getAsString();
    String quote = item.get("evidence").getAsString();
    if (value.length() > 200) throw new IllegalArgumentException("模型字段过长，请手工核对");
    Evidence.requireQuote(quote, source);
    if (name.equals("start") || name.equals("end"))
      Evidence.requireExplicitDate(value, quote, source);
    if (name.equals("location") && !quote.contains(value))
      throw new IllegalArgumentException("模型地点不在引用的原句中");
    if (name.equals("buffer") && !NoticeParser.hasBuffer(quote, Integer.parseInt(value)))
      throw new IllegalArgumentException("模型的提前量与原句不符");
    return value;
  }
}
