package cn.unipilot.gateway;

import static org.junit.Assert.*;

import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class GatewayServerTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  GatewayServer server;
  QqSignature signature;
  String base;
  final long now = 1800000000L;
  final HttpClient http = HttpClient.newHttpClient();
  final BlockingQueue<String> replies = new LinkedBlockingQueue<>();

  @Before
  public void setup() throws Exception {
    signature = new QqSignature("fixture-secret");
    GatewayStore store =
        new GatewayStore(folder.getRoot().toPath().resolve("data.bin"), new byte[32]);
    server =
        new GatewayServer(
            new InetSocketAddress("127.0.0.1", 0),
            store,
            signature,
            "test-app",
            (owner, id, text) -> replies.add(text),
            () -> now);
    server.start();
    base = "http://127.0.0.1:" + server.port();
  }

  @After
  public void close() {
    if (server != null) server.close();
  }

  HttpResponse<String> request(String path, String method, String token, String body)
      throws Exception {
    HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(base + path));
    if (token != null) r.header("Authorization", "Bearer " + token);
    return http.send(
        r.method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  HttpResponse<String> webhook(String raw, boolean valid) throws Exception {
    String sig = signature.sign("" + now, valid ? raw : raw + "tampered");
    HttpRequest r =
        HttpRequest.newBuilder(URI.create(base + "/webhooks/qq"))
            .header("X-Bot-Appid", "test-app")
            .header("X-Signature-Timestamp", "" + now)
            .header("X-Signature-Ed25519", sig)
            .POST(HttpRequest.BodyPublishers.ofString(raw))
            .build();
    return http.send(r, HttpResponse.BodyHandlers.ofString());
  }

  String message(String id, String content) {
    JsonObject d = new JsonObject();
    d.addProperty("id", id);
    d.addProperty("content", content);
    d.addProperty("message_type", 0);
    JsonObject author = new JsonObject();
    author.addProperty("user_openid", "test-owner");
    d.add("author", author);
    JsonObject envelope = new JsonObject();
    envelope.addProperty("op", 0);
    envelope.addProperty("t", "C2C_MESSAGE_CREATE");
    envelope.add("d", d);
    return envelope.toString();
  }

  JsonObject json(HttpResponse<String> response) {
    return JsonParser.parseString(response.body()).getAsJsonObject();
  }

  String bind() throws Exception {
    HttpResponse<String> created = request("/v1/pairings", "POST", null, "{}");
    assertEquals(201, created.statusCode());
    JsonObject p = json(created);
    String token = p.get("deviceToken").getAsString();
    assertEquals(
        200, webhook(message("bind", "绑定 " + p.get("code").getAsString()), true).statusCode());
    String reply = replies.poll(3, TimeUnit.SECONDS);
    assertNotNull(reply);
    Matcher m = Pattern.compile("校验码 (\\d{6})").matcher(reply);
    assertTrue(m.find());
    assertEquals(
        "WAITING_DEVICE",
        json(request("/v1/pairings/status", "GET", token, null)).get("status").getAsString());
    assertEquals(
        200,
        request("/v1/pairings/confirm", "POST", token, "{\"challenge\":\"" + m.group(1) + "\"}")
            .statusCode());
    return token;
  }

  @Test
  public void roundTripOverRealHttpPersistsBeforeAckAndDeduplicates() throws Exception {
    String token = bind(), raw = message("notice", "2027-01-06 例会改到 18:00 至 19:00");
    assertEquals(200, webhook(raw, true).statusCode());
    JsonArray inbox = json(request("/v1/messages", "GET", token, null)).getAsJsonArray("messages");
    assertEquals(1, inbox.size());
    String id = inbox.get(0).getAsJsonObject().get("id").getAsString();
    assertEquals(200, request("/v1/messages/" + id + "/ack", "POST", token, "{}").statusCode());
    assertEquals(200, webhook(raw, true).statusCode());
    assertEquals(
        0, json(request("/v1/messages", "GET", token, null)).getAsJsonArray("messages").size());
  }

  @Test
  public void rejectsInvalidSignatureAndUnauthorizedReading() throws Exception {
    String token = bind();
    assertEquals(401, webhook(message("bad", "secret"), false).statusCode());
    assertEquals(401, request("/v1/messages", "GET", null, null).statusCode());
    assertEquals(
        0, json(request("/v1/messages", "GET", token, null)).getAsJsonArray("messages").size());
  }

  @Test
  public void challengeIsSignedWithoutNeedingAnExistingDevice() throws Exception {
    String body = "{\"op\":13,\"d\":{\"plain_token\":\"fixture\",\"event_ts\":\"" + now + "\"}}";
    HttpResponse<String> response = request("/webhooks/qq", "POST", null, body);
    assertEquals(200, response.statusCode());
    assertEquals(
        signature.sign("" + now, "fixture"), json(response).get("signature").getAsString());
  }

  @Test
  public void nonPrivateEventDoesNotBecomeInboxMessage() throws Exception {
    String token = bind();
    String raw =
        message("group", "group text").replace("C2C_MESSAGE_CREATE", "GROUP_AT_MESSAGE_CREATE");
    assertEquals(200, webhook(raw, true).statusCode());
    assertEquals(
        0, json(request("/v1/messages", "GET", token, null)).getAsJsonArray("messages").size());
  }

  @Test
  public void challengeRejectsNonTokenInput() throws Exception {
    JsonObject data = new JsonObject();
    data.addProperty("plain_token", "invalid{token}");
    data.addProperty("event_ts", "" + now);
    JsonObject payload = new JsonObject();
    payload.addProperty("op", 13);
    payload.add("d", data);
    assertEquals(401, request("/webhooks/qq", "POST", null, payload.toString()).statusCode());
  }

  private String record(String id, int type, String parts) {
    JsonObject payload = JsonParser.parseString(message(id, "")).getAsJsonObject();
    JsonObject data = payload.getAsJsonObject("d");
    data.addProperty("message_type", type);
    data.add("msg_elements", JsonParser.parseString(parts));
    return payload.toString();
  }

  @Test
  public void signedNestedRecordsPreserveTextAndRejectPartialContent() throws Exception {
    String token = bind();
    String nested =
        record(
            "history",
            102,
            "[{\"message_type\":101,\"msg_elements\":[{\"message_type\":0,\"content\":\"高数作业\"},{\"message_type\":0,\"content\":\"2027-01-05"
                + " 20:00 前交\"}]}]");
    assertEquals(200, webhook(nested, true).statusCode());
    assertEquals(200, webhook(nested, true).statusCode());
    webhook(record("quote", 103, "[{\"message_type\":103,\"content\":\"/unipilot 解绑\"}]"), true);
    webhook(
        record("partial", 102, "[{\"message_type\":0,\"content\":\"高数作业\"},{\"message_type\":3}]"),
        true);
    webhook(record("empty", 102, "[]"), true);
    JsonArray rows = json(request("/v1/messages", "GET", token, null)).getAsJsonArray("messages");
    assertEquals(2, rows.size());
    assertEquals(
        "【QQ 聊天记录】\n高数作业\n2027-01-05 20:00 前交",
        rows.get(0).getAsJsonObject().get("text").getAsString());
    assertEquals(
        "【QQ 聊天记录】\n/unipilot 解绑", rows.get(1).getAsJsonObject().get("text").getAsString());
  }
}
