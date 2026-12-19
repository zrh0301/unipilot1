package cn.unipilot.gateway;

import java.net.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

public final class GatewayMain {
  private static String required(String name) {
    String v = System.getenv(name);
    if (v == null || v.isBlank())
      throw new IllegalArgumentException("Missing environment variable " + name);
    return v;
  }

  public static void main(String[] args) throws Exception {
    String appId = required("QQ_BOT_APP_ID"), secret = required("QQ_BOT_SECRET");
    byte[] key = Base64.getDecoder().decode(required("UNIPILOT_STORAGE_KEY"));
    Path dir = Path.of(System.getenv().getOrDefault("UNIPILOT_DATA_DIR", "gateway-data"));
    GatewayStore store = new GatewayStore(dir.resolve("inbox.bin"), key);
    QqApi api = new QqApi(appId, secret);
    GatewayServer server =
        new GatewayServer(
            new InetSocketAddress(
                "127.0.0.1",
                Integer.parseInt(System.getenv().getOrDefault("UNIPILOT_PORT", "8787"))),
            store,
            new QqSignature(secret),
            appId,
            api::reply,
            () -> Instant.now().getEpochSecond());
    ScheduledExecutorService cleanup = Executors.newSingleThreadScheduledExecutor();
    cleanup.scheduleAtFixedRate(
        () -> {
          try {
            store.cleanup(Instant.now().getEpochSecond());
          } catch (Exception e) {
            System.err.println("Inbox cleanup failed; check storage availability.");
          }
        },
        60,
        60,
        TimeUnit.SECONDS);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.close();
                  cleanup.shutdownNow();
                }));
    server.start();
    System.out.println(
        "UniPilot gateway listening on loopback. Configure HTTPS reverse proxy before platform"
            + " use.");
  }
}
