package cn.unipilot.app;

import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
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

  static final class Delivery {
    int added, planned;
    boolean retry;
  }

  public int sync() throws Exception {
    return sync(false, () -> true).added;
  }

  Delivery sync(boolean automate, java.util.function.BooleanSupplier active) throws Exception {
    String token = settings.get("deviceToken");
    if (token.trim().isEmpty()) throw new IllegalStateException("请先绑定 QQ");
    String url = endpoint("/v1/messages");
    JsonArray messages = Network.request(url, "GET", token, null).getAsJsonArray("messages");
    Delivery result = new Delivery();
    if (messages.isEmpty()) return result;
    List<String> acks = new ArrayList<>();
    long now = Time.now();
    synchronized (repo) {
      if (!active.getAsBoolean() || !token.equals(settings.get("deviceToken"))) return result;
      SecretaryProfile profile = automate ? settings.secretaryProfile() : new SecretaryProfile();
      State s = repo.load();
      long expected = s.revision;
      for (JsonElement item : messages) {
        JsonObject m = item.getAsJsonObject();
        String id = m.get("id").getAsString(), text = m.get("text").getAsString();
        if (!id.matches("[a-f0-9-]{36}") || text.trim().isEmpty() || text.length() > 12000)
          continue;
        acks.add(id);
        if (s.inbox.stream().anyMatch(i -> i.id.equals("qq:" + id))) continue;
        long received = m.has("received") ? m.get("received").getAsLong() / 60 : now;
        if (received <= 0 || received > now) received = now;
        Inbox entry = new Inbox("qq:" + id, text, "QQ 私聊（原转发时刻未核实）", received);
        s.inbox.add(entry);
        result.added++;
        if (automate) {
          QqPlan plan = QqPlan.preview(s, entry, profile, now);
          if (plan.automatic()) {
            s = plan.apply(s, now, false);
            result.planned++;
          } else {
            entry.suggested = plan.ready();
            entry.note = plan.reason + (plan.ready() ? "\n" + plan.summary : "");
          }
        }
      }
      if (!active.getAsBoolean()) return new Delivery();
      if (result.added > 0) repo.save(s, expected, false);
    }
    // Retry an interrupted acknowledgement without replaying the already saved plan.
    for (String id : acks) {
      if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) break;
      try {
        Network.request(url + "/" + id + "/ack", "POST", token, new JsonObject());
      } catch (java.io.IOException failure) {
        result.retry = true;
        break;
      }
    }
    return result;
  }

  public void unbind() throws Exception {
    Network.request(endpoint("/v1/binding"), "DELETE", settings.get("deviceToken"), null);
    settings.set("deviceToken", "");
  }
}
