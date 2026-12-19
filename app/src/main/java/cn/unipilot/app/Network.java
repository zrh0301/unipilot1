package cn.unipilot.app;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Requests are performed only by explicit UI actions. Redirects never forward credentials. */
public final class Network {
  private Network() {}

  static final class HttpFailure extends IOException {
    final int status;

    HttpFailure(int status) {
      super("服务请求失败（HTTP " + status + "）");
      this.status = status;
    }
  }

  static final class ResponseFailure extends IOException {
    ResponseFailure() {
      super("服务返回的内容不是有效 JSON");
    }
  }

  public static void validate(String endpoint, boolean localAllowed) {
    URI u = URI.create(endpoint);
    String host = u.getHost();
    boolean local =
        localAllowed
            && ("localhost".equals(host) || "127.0.0.1".equals(host) || "10.0.2.2".equals(host));
    if (host == null
        || u.getUserInfo() != null
        || u.getFragment() != null
        || u.getQuery() != null
        || !("https".equals(u.getScheme()) || local && "http".equals(u.getScheme())))
      throw new IllegalArgumentException("请使用 HTTPS 地址，本机调试仅允许回环地址");
  }

  public static JsonObject request(String endpoint, String method, String token, JsonObject body)
      throws Exception {
    validate(endpoint, true);
    if (body != null && body.has("messages")) body = UploadReview.approve(endpoint, body);
    return send(
        endpoint,
        method,
        token,
        body,
        10000,
        endpoint.endsWith("/chat/completions") ? 60000 : 30000);
  }

  static JsonObject weather(String endpoint, boolean brief) throws Exception {
    URI uri = URI.create(endpoint);
    boolean allowed =
        ("geocoding-api.open-meteo.com".equals(uri.getHost()) && "/v1/search".equals(uri.getPath()))
            || ("api.open-meteo.com".equals(uri.getHost()) && "/v1/forecast".equals(uri.getPath()));
    if (!allowed
        || !"https".equals(uri.getScheme())
        || uri.getUserInfo() != null
        || uri.getPort() != -1
        || uri.getFragment() != null) throw new IllegalArgumentException("天气地址不正确");
    return send(endpoint, "GET", null, null, brief ? 1800 : 6500, brief ? 2000 : 10000);
  }

  private static JsonObject send(
      String endpoint, String method, String token, JsonObject body, int connect, int read)
      throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(endpoint).openConnection();
    c.setInstanceFollowRedirects(false);
    c.setConnectTimeout(connect);
    c.setReadTimeout(read);
    c.setRequestMethod(method);
    c.setRequestProperty("Accept", "application/json");
    if (token != null && !token.trim().isEmpty())
      c.setRequestProperty("Authorization", "Bearer " + token);
    try {
      if (body != null) {
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try (OutputStream out = c.getOutputStream()) {
          out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
      }
      int status = c.getResponseCode();
      if (status < 200 || status >= 300) throw new HttpFailure(status);
      try (InputStream in = c.getInputStream();
          ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) != -1) {
          out.write(buffer, 0, n);
          if (out.size() > 262144) throw new IOException("服务响应过大");
        }
        try {
          return JsonParser.parseString(out.toString(StandardCharsets.UTF_8.name()))
              .getAsJsonObject();
        } catch (JsonParseException | IllegalStateException invalid) {
          throw new ResponseFailure();
        }
      }
    } finally {
      c.disconnect();
    }
  }
}
