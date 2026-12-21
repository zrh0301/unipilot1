package cn.unipilot.gateway;

import com.google.gson.*;

/** Only complete text deliveries are schedulable. No fetching links or guessing card contents. */
final class QqText {
  private final StringBuilder body = new StringBuilder();
  private int nodes;

  static String read(JsonObject data) {
    try {
      int type = type(data);
      QqText message = new QqText();
      if (!message.collect(data, 0)) return "";
      String content = message.body.toString().trim();
      if (content.isEmpty() || type == 0) return content;
      // A pairing or unbind command inside a quote must remain inert.
      return "【QQ 聊天记录】\n" + content;
    } catch (IllegalStateException | NumberFormatException | UnsupportedOperationException e) {
      return "";
    }
  }

  private static int type(JsonObject node) {
    return node.has("message_type") ? node.get("message_type").getAsInt() : 0;
  }

  private boolean collect(JsonObject node, int depth) {
    if (++nodes > 120 || depth > 6 || node.has("ark_data") && !node.get("ark_data").isJsonNull())
      return false;
    if (node.has("attachments")
        && !node.get("attachments").isJsonNull()
        && !node.getAsJsonArray("attachments").isEmpty()) return false;
    int type = type(node);
    if (type != 0 && type != 101 && type != 102 && type != 103) return false;
    JsonElement parts = node.get("msg_elements");
    boolean nested = parts != null && !parts.isJsonNull() && !parts.getAsJsonArray().isEmpty();
    if (nested) {
      if (type == 0) return false;
      for (JsonElement child : parts.getAsJsonArray()) {
        if (!child.isJsonObject() || !collect(child.getAsJsonObject(), depth + 1)) return false;
      }
      if (type != 103) return true;
    } else if (type == 101 || type == 102 || type == 103 && depth == 0) return false;
    JsonElement raw = node.get("content");
    if (raw == null || !raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString())
      return nested;
    String text = raw.getAsString().trim();
    if (text.isEmpty()) return nested;
    if (body.length() > 0) body.append('\n');
    body.append(text);
    return body.length() <= 12000;
  }
}
