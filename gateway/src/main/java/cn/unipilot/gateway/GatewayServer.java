package cn.unipilot.gateway;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

public final class GatewayServer implements AutoCloseable {
  @FunctionalInterface
  public interface Reply {
    void send(String owner, String id, String text) throws Exception;
  }

  private final HttpServer server;
  private final ExecutorService workers;
  private final ThreadPoolExecutor replies;
  private final GatewayStore store;
  private final QqSignature signature;
  private final String appId;
  private final Reply reply;
  private final LongSupplier clock;
  private final Map<String, long[]> limits = new HashMap<>();

  public GatewayServer(
      InetSocketAddress address,
      GatewayStore store,
      QqSignature signature,
      String appId,
      Reply reply,
      LongSupplier clock)
      throws IOException {
    this.store = store;
    this.signature = signature;
    this.appId = appId;
    this.reply = reply;
    this.clock = clock;
    server = HttpServer.create(address, 32);
    workers = Executors.newFixedThreadPool(4);
    replies =
        new ThreadPoolExecutor(
            1,
            2,
            30,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64),
            new ThreadPoolExecutor.DiscardPolicy());
    server.setExecutor(workers);
    server.createContext("/", this::handle);
  }

  public void start() {
    server.start();
  }

  public int port() {
    return server.getAddress().getPort();
  }

  private synchronized boolean allowed(String key, long now, int cap) {
    if (limits.size() > 4096) limits.entrySet().removeIf(e -> now - e.getValue()[0] > 600);
    if (limits.size() > 4096 && !limits.containsKey(key)) return false;
    long[] value = limits.computeIfAbsent(key, k -> new long[] {now, 0});
    if (now - value[0] > 600) {
      value[0] = now;
      value[1] = 0;
    }
    return ++value[1] <= cap;
  }

  private static byte[] body(HttpExchange x) throws IOException {
    try (InputStream in = x.getRequestBody();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] b = new byte[4096];
      int n;
      while ((n = in.read(b)) != -1) {
        out.write(b, 0, n);
        if (out.size() > 65536) throw new IllegalArgumentException("Body too large");
      }
      return out.toByteArray();
    }
  }

  private static String token(HttpExchange x) {
    String h = x.getRequestHeaders().getFirst("Authorization");
    if (h == null || !h.startsWith("Bearer ")) throw new SecurityException("Unauthorized");
    return h.substring(7);
  }

  private static void respond(HttpExchange x, int code, Object value) throws IOException {
    byte[] b = new Gson().toJson(value).getBytes(StandardCharsets.UTF_8);
    x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
    x.getResponseHeaders().set("Cache-Control", "no-store");
    x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
    x.sendResponseHeaders(code, b.length);
    try (OutputStream out = x.getResponseBody()) {
      out.write(b);
    }
  }

  private void handle(HttpExchange x) throws IOException {
    try {
      long now = clock.getAsLong();
      String path = x.getRequestURI().getPath(), method = x.getRequestMethod();
      if (x.getRequestURI().getRawQuery() != null) {
        respond(x, 400, Map.of("error", "query_not_supported"));
        return;
      }
      if ("/health".equals(path) && "GET".equals(method)) {
        respond(x, 200, Map.of("status", "ok"));
        return;
      }
      if ("/webhooks/qq".equals(path) && "POST".equals(method)) {
        webhook(x, body(x), now);
        return;
      }
      if ("/v1/pairings".equals(path) && "POST".equals(method)) {
        if (!allowed(x.getRemoteAddress().getAddress().getHostAddress(), now, 10)) {
          respond(x, 429, Map.of("error", "rate_limit"));
          return;
        }
        body(x);
        respond(x, 201, store.begin(now));
        return;
      }
      String credential = token(x);
      if ("/v1/pairings/status".equals(path) && "GET".equals(method)) {
        respond(x, 200, store.status(credential, now));
        return;
      }
      if ("/v1/pairings/confirm".equals(path) && "POST".equals(method)) {
        JsonObject b =
            JsonParser.parseString(new String(body(x), StandardCharsets.UTF_8)).getAsJsonObject();
        store.confirm(credential, b.has("challenge") ? b.get("challenge").getAsString() : "", now);
        respond(x, 200, Map.of("status", "BOUND"));
        return;
      }
      if ("/v1/messages".equals(path) && "GET".equals(method)) {
        respond(x, 200, Map.of("messages", store.messages(credential, now)));
        return;
      }
      if (path.matches("/v1/messages/[a-f0-9-]{36}/ack") && "POST".equals(method)) {
        body(x);
        store.ack(credential, path.split("/")[3], now);
        respond(x, 200, Map.of("ok", true));
        return;
      }
      if ("/v1/binding".equals(path) && "DELETE".equals(method)) {
        store.unbind(credential, now);
        respond(x, 200, Map.of("ok", true));
        return;
      }
      respond(x, 404, Map.of("error", "not_found"));
    } catch (SecurityException e) {
      respond(x, 401, Map.of("error", "unauthorized"));
    } catch (IllegalArgumentException | NullPointerException | IllegalStateException e) {
      respond(x, 400, Map.of("error", "invalid_request"));
    } catch (Exception e) {
      respond(x, 503, Map.of("error", "temporary_failure"));
    } finally {
      x.close();
    }
  }

  private void webhook(HttpExchange x, byte[] raw, long now) throws Exception {
    JsonObject payload =
        JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
    String bot = x.getRequestHeaders().getFirst("X-Bot-Appid");
    if (bot != null && !appId.equals(bot)) throw new SecurityException("Wrong bot");
    int op = payload.get("op").getAsInt();
    if (op == 13) {
      if (!allowed("challenge:" + x.getRemoteAddress().getAddress().getHostAddress(), now, 120))
        throw new SecurityException("Rate limit");
      JsonObject d = payload.getAsJsonObject("d");
      String ts = d.get("event_ts").getAsString(), plain = d.get("plain_token").getAsString();
      if (!plain.matches("[A-Za-z0-9_+/=-]{1,256}")
          || plain.length() > 256
          || Math.abs(Math.subtractExact(Long.parseLong(ts), now)) > 300)
        throw new SecurityException("Expired challenge");
      respond(x, 200, Map.of("plain_token", plain, "signature", signature.sign(ts, plain)));
      return;
    }
    String ts = x.getRequestHeaders().getFirst("X-Signature-Timestamp"),
        sig = x.getRequestHeaders().getFirst("X-Signature-Ed25519");
    if (!signature.verify(ts, raw, sig, now))
      throw new SecurityException("Invalid webhook signature");
    if (op != 0
        || !payload.has("t")
        || !"C2C_MESSAGE_CREATE".equals(payload.get("t").getAsString())) {
      respond(x, 200, Map.of("op", 12));
      return;
    }
    JsonObject data = payload.getAsJsonObject("d");
    String owner = data.getAsJsonObject("author").get("user_openid").getAsString();
    String messageId = data.get("id").getAsString();
    String index = "";
    if (data.has("msg_seq")) index = "seq=" + data.get("msg_seq").getAsString();
    if (data.has("message_scene") && data.getAsJsonObject("message_scene").has("ext")) {
      for (JsonElement v : data.getAsJsonObject("message_scene").getAsJsonArray("ext")) {
        String e = v.getAsString();
        if (e.startsWith("msg_idx=")) index += ";" + e;
      }
    }
    int type = data.has("message_type") ? data.get("message_type").getAsInt() : 0;
    String content = type == 0 && data.has("content") ? data.get("content").getAsString() : "";
    String receipt = store.onText(owner, messageId, index, content, now);
    // Acknowledge only after durable storage. A failed receipt never causes duplicate schedules.
    respond(x, 200, Map.of("op", 12));
    if (receipt != null)
      replies.execute(
          () -> {
            try {
              reply.send(owner, messageId, receipt);
            } catch (Exception e) {
              System.err.println("QQ receipt failed; inbox state is unchanged.");
            }
          });
  }

  @Override
  public void close() {
    server.stop(0);
    workers.shutdownNow();
    replies.shutdownNow();
  }
}
