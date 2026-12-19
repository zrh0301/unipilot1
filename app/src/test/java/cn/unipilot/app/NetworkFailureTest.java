package cn.unipilot.app;

import static org.junit.Assert.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.junit.*;

/** Minimal loopback HTTP fixture, requiring no Android network or external service. */
public class NetworkFailureTest {
  private ServerSocket server;
  private ExecutorService listener;
  private String root;

  @Before
  public void start() throws Exception {
    server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
    root = "http://127.0.0.1:" + server.getLocalPort();
    listener = Executors.newSingleThreadExecutor();
    listener.submit(
        () -> {
          while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
              socket.setSoTimeout(3000);
              BufferedReader reader =
                  new BufferedReader(
                      new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
              String line = reader.readLine();
              if (line == null) continue;
              String path = line.split(" ")[1];
              while ((line = reader.readLine()) != null && !line.isEmpty()) {}
              int status = path.equals("/limited") ? 429 : 200;
              String text =
                  path.equals("/limited")
                      ? "{\"error\":{\"message\":\"private details must not be displayed\"}}"
                      : path.equals("/invalid") ? "invalid upstream page" : "{\"ok\":true}";
              byte[] payload = text.getBytes(StandardCharsets.UTF_8);
              OutputStream out = socket.getOutputStream();
              out.write(
                  ("HTTP/1.1 "
                          + status
                          + " "
                          + (status == 200 ? "OK" : "Too Many Requests")
                          + "\r\nContent-Type: application/json\r\nContent-Length: "
                          + payload.length
                          + "\r\nConnection: close\r\n\r\n")
                      .getBytes(StandardCharsets.US_ASCII));
              out.write(payload);
              out.flush();
            } catch (IOException e) {
              if (!server.isClosed()) throw new UncheckedIOException(e);
            }
          }
        });
  }

  @After
  public void close() throws Exception {
    if (server != null) server.close();
    if (listener != null) {
      listener.shutdownNow();
      assertTrue(listener.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  public void httpStatusSurvivesWithoutExposingRawServiceBody() throws Exception {
    Network.HttpFailure error =
        assertThrows(
            Network.HttpFailure.class, () -> Network.request(root + "/limited", "GET", null, null));
    assertEquals(429, error.status);
    assertFalse(error.getMessage().contains("private details"));
    assertTrue(AssistantErrors.describe(error, AssistantErrors.Stage.MODEL).contains("HTTP 429"));
  }

  @Test
  public void malformedResponseIsSeparateFromConnectionFailureAndNextRequestWorks()
      throws Exception {
    Network.ResponseFailure error =
        assertThrows(
            Network.ResponseFailure.class,
            () -> Network.request(root + "/invalid", "GET", null, null));
    assertTrue(AssistantErrors.describe(error, AssistantErrors.Stage.MODEL).contains("已经响应"));
    assertTrue(Network.request(root + "/object", "GET", null, null).get("ok").getAsBoolean());
  }
}
