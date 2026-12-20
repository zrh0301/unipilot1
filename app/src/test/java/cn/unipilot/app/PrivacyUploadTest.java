package cn.unipilot.app;

import static cn.unipilot.app.SecretaryChatTest.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog;

import android.app.*;
import android.graphics.*;
import android.os.Looper;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.*;
import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = AndroidFlowTest.EphemeralKey.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class PrivacyUploadTest {
  private static AlertDialog waitReview() throws Exception {
    until("应当先弹出外发核对", () -> getLatestAlertDialog() != null && getLatestAlertDialog().isShowing());
    return getLatestAlertDialog();
  }

  private static void press(AlertDialog d, int which) {
    d.getButton(which).performClick();
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void historyDocumentsAndPendingItemsAreSanitizedWithoutAlteringLocalData() {
    Secretary.Memory m = new Secretary.Memory();
    m.messages.add(new Secretary.Message("user", "我叫张三，周六去看展", false));
    m.messages.add(new Secretary.Message("assistant", "请联系李四，电话13800001234", false));
    m.messages.add(new Secretary.Message("user", "[文件] rare-private-name.txt", false));
    m.document = new Secretary.Document("rare-private-name.txt", "住址：长安路123号，下午14:00去图书馆");
    Secretary.Item pending = new Secretary.Item();
    pending.title = "和王小明见面";
    pending.place = "和平路35号";
    m.pending.add(pending);
    for (int i = 0; i < 2; i++) {
      String request = SecretaryCloud.body("test", m, Time.now()).toString();
      for (String raw :
          new String[] {"张三", "李四", "13800001234", "rare-private-name", "长安路", "王小明", "和平路"})
        assertFalse(raw, request.contains(raw));
      assertTrue(request.contains("14:00去图书馆"));
    }
    assertTrue(m.document.content.contains("长安路"));
    assertEquals("和平路35号", pending.place);
    String source = "姓名：张三，电话13800001234，明天14:00复习";
    for (JsonObject o :
        new JsonObject[] {StudyCloud.body("test", source), TimetableAi.request("test", source)}) {
      assertFalse(o.toString().contains("张三"));
      assertFalse(o.toString().contains("13800001234"));
      assertTrue(o.toString().contains("14:00"));
    }
  }

  @Test
  public void cancellationSendsNothingAndFinalBytesMatchReviewedText() throws Exception {
    try (var controller = Robolectric.buildActivity(Activity.class).setup();
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      String endpoint = "http://127.0.0.1:" + server.getLocalPort() + "/chat/completions";
      new Settings(controller.get()).set(PrivateTerms.KEY, "village-alpha");
      JsonObject body = StudyCloud.body("test", "ok");
      body.getAsJsonArray("messages")
          .get(1)
          .getAsJsonObject()
          .addProperty("content", "我叫张三，电话13800001234，私密代号，village-alpha，周六去看展");
      Callable<JsonObject> call = () -> Network.request(endpoint, "POST", "synthetic", body);
      Future<JsonObject> cancelled = UniPilotApp.WORK.submit(call);
      press(waitReview(), AlertDialog.BUTTON_NEGATIVE);
      assertTrue(
          assertThrows(ExecutionException.class, () -> cancelled.get(5, TimeUnit.SECONDS))
                  .getCause()
              instanceof UploadReview.Cancelled);
      server.setSoTimeout(100);
      assertThrows(SocketTimeoutException.class, server::accept);
      Future<JsonObject> approved = UniPilotApp.WORK.submit(call);
      AlertDialog d = waitReview();
      View root = d.getWindow().getDecorView();
      all(root, EditText.class).get(0).setText("私密代号");
      press(d, AlertDialog.BUTTON_POSITIVE);
      assertTrue(d.isShowing());
      press(d, AlertDialog.BUTTON_POSITIVE);
      server.setSoTimeout(5000);
      try (Socket socket = server.accept()) {
        socket.setSoTimeout(5000);
        InputStream in = socket.getInputStream();
        StringBuilder headers = new StringBuilder();
        while (!headers.toString().endsWith("\r\n\r\n")) {
          int next = in.read();
          assertTrue(next >= 0);
          headers.append((char) next);
        }
        int length = 0;
        for (String line : headers.toString().split("\r\n"))
          if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:"))
            length = Integer.parseInt(line.split(":")[1].trim());
        assertTrue(length > 0);
        byte[] payload = new byte[length];
        new DataInputStream(in).readFully(payload);
        String wire = new String(payload, StandardCharsets.UTF_8);
        assertTrue(wire.contains("周六去看展"));
        assertFalse(wire.contains("张三"));
        assertFalse(wire.contains("13800001234"));
        assertFalse(wire.contains("私密代号"));
        assertTrue(wire.contains("【隐藏】"));
        assertFalse(wire.contains("village-alpha"));
        socket
            .getOutputStream()
            .write(
                "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}"
                    .getBytes(StandardCharsets.US_ASCII));
      }
      assertTrue(approved.get(5, TimeUnit.SECONDS).entrySet().isEmpty());
      assertTrue(body.toString().contains("私密代号"));
    }
  }

  @Test
  public void leavingTheActivityCancelsOutstandingApproval() throws Exception {
    try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
      Future<JsonObject> approval =
          UniPilotApp.WORK.submit(
              () -> UploadReview.approve("https://example.org", StudyCloud.body("test", "张三")));
      waitReview();
      controller.pause();
      shadowOf(Looper.getMainLooper()).idle();
      assertTrue(
          assertThrows(ExecutionException.class, () -> approval.get(5, TimeUnit.SECONDS)).getCause()
              instanceof UploadReview.Cancelled);
      controller.resume();
    }
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(shadows = {AndroidFlowTest.EphemeralKey.class, OcrFlowTest.Reader.class})
  public void imageMustBeAcknowledgedAndOnlyPaintedPixelsAreExported() throws Exception {
    try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
      new Settings(controller.get()).set(PrivateTerms.KEY, "私密代号");
      Bitmap input = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888);
      input.eraseColor(Color.WHITE);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      input.compress(Bitmap.CompressFormat.JPEG, 90, out);
      JsonObject msg = StudyCloud.body("demo", "test");
      JsonObject part = new JsonObject(), url = new JsonObject();
      part.addProperty("type", "image_url");
      url.addProperty(
          "url",
          "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
      part.add("image_url", url);
      JsonArray content = new JsonArray();
      content.add(part);
      msg.getAsJsonArray("messages").get(1).getAsJsonObject().add("content", content);
      OcrFlowTest.Reader.fail = true;
      try {
        Future<JsonObject> failed =
            UniPilotApp.WORK.submit(() -> UploadReview.approve("https://example.org", msg));
        assertTrue(
            assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS)).getCause()
                instanceof LocalOcr.Failure);
      } finally {
        OcrFlowTest.Reader.fail = false;
      }
      Future<JsonObject> output =
          UniPilotApp.WORK.submit(() -> UploadReview.approve("https://example.org", msg));
      AlertDialog d = waitReview();
      press(d, AlertDialog.BUTTON_POSITIVE);
      assertTrue(d.isShowing());
      assertFalse(output.isDone());
      View root = d.getWindow().getDecorView();
      View mask =
          all(root, View.class).stream()
              .filter(v -> "在图片上拖动涂黑敏感区域".equals(v.getContentDescription()))
              .findFirst()
              .get();
      mask.layout(0, 0, 240, 240);
      mask.draw(new Canvas(Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)));
      mask.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 120, 120, 0));
      mask.onTouchEvent(MotionEvent.obtain(0, 1, MotionEvent.ACTION_UP, 120, 120, 0));
      all(root, CheckBox.class).get(0).setChecked(true);
      press(d, AlertDialog.BUTTON_POSITIVE);
      String image =
          output
              .get(5, TimeUnit.SECONDS)
              .getAsJsonArray("messages")
              .get(1)
              .getAsJsonObject()
              .getAsJsonArray("content")
              .get(0)
              .getAsJsonObject()
              .getAsJsonObject("image_url")
              .get("url")
              .getAsString();
      byte[] bytes = Base64.decode(image.split(",")[1], Base64.NO_WRAP);
      Bitmap reviewed = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
      for (int y : new int[] {30, 75, 165, 120})
        assertTrue("expected opaque mask at " + y, Color.red(reviewed.getPixel(120, y)) < 40);
      assertTrue(Color.red(reviewed.getPixel(120, 200)) > 220);
      assertTrue(Color.red(reviewed.getPixel(5, 5)) > 220);
    }
  }

  private Future<JsonObject> approve(Secretary.Memory memory) {
    JsonObject body = SecretaryCloud.body("test", memory, Time.now());
    return UniPilotApp.WORK.submit(() -> UploadReview.approve("https://example.org", body));
  }

  @Test
  public void ordinaryMessagesSkipReviewAndOnlyNewRiskShowsMaskedExcerpts() throws Exception {
    try (var screen = Robolectric.buildActivity(Activity.class).setup()) {
      UploadReview.forgetHistory();
      Secretary.Memory m = new Secretary.Memory();
      m.messages.add(new Secretary.Message("user", "16:30开始读论文，大概1个小时", false));
      assertTrue(approve(m).get(5, TimeUnit.SECONDS).toString().contains("读论文"));
      m.messages.add(new Secretary.Message("assistant", "好，建议安排在下午。", false));
      m.messages.add(new Secretary.Message("user", "联系张三，电话13800001234", false));
      Future<JsonObject> pending = approve(m);
      AlertDialog dialog = waitReview();
      View root = dialog.getWindow().getDecorView();
      assertTrue(contains(root, "【号码】"));
      for (String text : new String[] {"私人秘书", "longTerm", "张三", "13800001234", "读论文"})
        assertFalse(text, contains(root, text));
      press(dialog, AlertDialog.BUTTON_POSITIVE);
      assertFalse(pending.get(5, TimeUnit.SECONDS).toString().contains("13800001234"));
      m.messages.add(new Secretary.Message("assistant", "还需要多久？", false));
      m.messages.add(new Secretary.Message("user", "半小时", false));
      assertTrue(approve(m).get(5, TimeUnit.SECONDS).toString().contains("【号码】"));
      m.messages.add(new Secretary.Message("assistant", "好。", false));
      m.messages.add(new Secretary.Message("user", "联系张三，电话13800001234", false));
      Future<JsonObject> repeated = approve(m);
      press(waitReview(), AlertDialog.BUTTON_POSITIVE);
      repeated.get(5, TimeUnit.SECONDS);
    }
  }

  @Test
  public void privatePendingItemIsReviewedWithoutShowingInstructions() throws Exception {
    try (var screen = Robolectric.buildActivity(Activity.class).setup()) {
      UploadReview.forgetHistory();
      new Settings(screen.get()).set(PrivateTerms.KEY, "小屋甲\n待安排");
      Secretary.Memory m = new Secretary.Memory();
      m.messages.add(new Secretary.Message("user", "换一天", false));
      Secretary.Item item = new Secretary.Item();
      item.place = "小屋甲";
      item.title = "读论文";
      m.pending.add(item);
      Future<JsonObject> pending = approve(m);
      AlertDialog dialog = waitReview();
      View root = dialog.getWindow().getDecorView();
      assertTrue(contains(root, "待安排事项"));
      assertFalse(contains(root, "私人秘书"));
      assertFalse(contains(root, "小屋甲"));
      press(dialog, AlertDialog.BUTTON_POSITIVE);
      assertFalse(pending.get(5, TimeUnit.SECONDS).toString().contains("小屋甲"));
    }
  }
}
