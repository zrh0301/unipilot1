package cn.unipilot.gateway;

import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;

/** Platform replies contain receipt/binding information only. */
public final class QqApi {
  private final String appId, secret;
  private final HttpClient client;
  private String accessToken;
  private long expires;

  public QqApi(String appId, String secret) {
    this.appId = appId;
    this.secret = secret;
    client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  private synchronized String token() throws Exception {
    long now = System.currentTimeMillis() / 1000;
    if (accessToken != null && now + 60 < expires) return accessToken;
    JsonObject body = new JsonObject();
    body.addProperty("appId", appId);
    body.addProperty("clientSecret", secret);
    JsonObject result = post("https://bots.qq.com/app/getAppAccessToken", null, body);
    accessToken = result.get("access_token").getAsString();
    expires = now + result.get("expires_in").getAsLong();
    return accessToken;
  }

  private JsonObject post(String url, String token, JsonObject body) throws Exception {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json");
    if (token != null) builder.header("Authorization", "QQBot " + token);
    HttpResponse<String> response =
        client.send(
            builder.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
            HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() < 200 || response.statusCode() >= 300)
      throw new java.io.IOException("QQ request failed");
    return JsonParser.parseString(response.body()).getAsJsonObject();
  }

  public void reply(String owner, String messageId, String text) throws Exception {
    if (!owner.matches("[A-Za-z0-9_-]{1,128}"))
      throw new IllegalArgumentException("Invalid recipient");
    JsonObject body = new JsonObject();
    body.addProperty("msg_type", 0);
    body.addProperty("content", text);
    body.addProperty("msg_id", messageId);
    body.addProperty("msg_seq", 1);
    post("https://api.sgroup.qq.com/v2/users/" + owner + "/messages", token(), body);
  }
}
