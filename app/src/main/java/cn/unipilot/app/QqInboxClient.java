package cn.unipilot.app;

import cn.unipilot.core.Model.*;
import cn.unipilot.core.Time;
import com.google.gson.*;
import java.util.*;

public final class QqInboxClient {
  private final Settings settings;
  private final Repository repo;

  public QqInboxClient(Settings settings, Repository repo) {
    this.settings = settings;
    this.repo = repo;
  }

  private String endpoint(String path) throws Exception {
    String base = settings.get("qqUrl").replaceAll("/+$", "");
    Network.validate(base, true);
    return base + path;
  }

  public JsonObject beginPairing() throws Exception {
    JsonObject result = Network.request(endpoint("/v1/pairings"), "POST", null, new JsonObject());
    settings.set("deviceToken", result.get("deviceToken").getAsString());
    return result;
  }

  public JsonObject status() throws Exception {
    return Network.request(
        endpoint("/v1/pairings/status"), "GET", settings.get("deviceToken"), null);
  }

  public void confirm(String challenge) throws Exception {
    JsonObject body = new JsonObject();
    body.addProperty("challenge", challenge);
    Network.request(endpoint("/v1/pairings/confirm"), "POST", settings.get("deviceToken"), body);
  }

  public int sync() throws Exception {
    String token = settings.get("deviceToken");
    if (token.trim().isEmpty()) throw new IllegalStateException("请先绑定 QQ");
    JsonArray messages =
        Network.request(endpoint("/v1/messages"), "GET", token, null).getAsJsonArray("messages");
    List<String> acknowledgments = new ArrayList<>();
    State s = repo.load();
    int added = 0;
    for (JsonElement item : messages) {
      JsonObject m = item.getAsJsonObject();
      String id = m.get("id").getAsString(), text = m.get("text").getAsString();
      if (text.trim().isEmpty() || text.length() > 12000) continue;
      boolean exists = s.inbox.stream().anyMatch(i -> i.id.equals("qq:" + id));
      if (!exists) {
        s.inbox.add(new Inbox("qq:" + id, text, "QQ 私聊（原转发时刻未核实）", Time.now()));
        added++;
      }
      acknowledgments.add(id);
    }
    // Crash before ack is harmless: the persisted opaque ID deduplicates the next delivery.
    if (added > 0) repo.save(s, s.revision, false);
    for (String id : acknowledgments)
      Network.request(endpoint("/v1/messages/" + id + "/ack"), "POST", token, new JsonObject());
    return added;
  }

  public void unbind() throws Exception {
    Network.request(endpoint("/v1/binding"), "DELETE", settings.get("deviceToken"), null);
    settings.set("deviceToken", "");
  }
}
