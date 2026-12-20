package cn.unipilot.app;

import static cn.unipilot.app.SecretaryChatTest.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    shadows = {AndroidFlowTest.EphemeralKey.class, OcrFlowTest.Reader.class, ModelTransport.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class OcrFlowTest {
  // Only replace the Android-native engine, exercising real PDF rendering and image masking.
  @Implements(value = LocalOcr.class, isInAndroidSdk = false)
  public static class Reader {
    static int calls;
    static Bitmap last;
    static int center;
    static boolean fail;

    @Implementation
    protected List<LocalOcr.Line> recognize(Bitmap input) throws LocalOcr.Failure {
      calls++;
      last = input;
      center = input.getPixel(input.getWidth() / 2, input.getHeight() / 2);
      if (fail) throw new LocalOcr.Failure();
      return Arrays.asList(
          new LocalOcr.Line("姓 名：张 三", new Rect(30, 20, 195, 48)),
          new LocalOcr.Line("138 0000 1234", new Rect(30, 60, 210, 88)),
          new LocalOcr.Line("私密代号", new Rect(30, 155, 170, 182)),
          new LocalOcr.Line("实验报告 14:00", new Rect(30, 190, 210, 216)));
    }
  }

  private final Context app = RuntimeEnvironment.getApplication();

  @Before
  public void init() throws Exception {
    Reader.calls = 0;
    Reader.last = null;
    Reader.fail = false;
    PDFBoxResourceLoader.init(app);
    new SecretaryChatTest().setup();
    new Settings(app).set(PrivateTerms.KEY, "私密代号");
  }

  private byte[] jpeg() {
    Bitmap image = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888);
    image.eraseColor(Color.RED);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 95, bytes));
    return bytes.toByteArray();
  }

  private byte[] pdf() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (PDDocument doc = new PDDocument()) {
      for (int i = 0; i < 3; i++) {
        PDPage page = new PDPage();
        doc.addPage(page);
        try (PDPageContentStream writer = new PDPageContentStream(doc, page)) {
          if (i == 1)
            writer.drawImage(JPEGFactory.createFromByteArray(doc, jpeg()), 0, 0, 580, 750);
          writer.beginText();
          writer.setFont(PDType1Font.HELVETICA, 12);
          writer.newLineAtOffset(32, 760);
          writer.showText(new String[] {"FIRST_NATIVE", "2", "LAST_NATIVE"}[i]);
          writer.endText();
        }
      }
      doc.save(bytes);
    }
    return bytes.toByteArray();
  }

  @Test
  public void mixedPdfPreservesOrderAndOnlyRendersScans() throws Exception {
    String text = StudyFiles.decode(app, pdf()).content;
    assertEquals(1, Reader.calls);
    assertTrue(Reader.last.isRecycled());
    assertTrue(Color.red(Reader.center) > 230);
    assertTrue(Color.green(Reader.center) < 24);
    assertTrue(text.indexOf("FIRST_NATIVE") >= 0);
    assertTrue(text.indexOf("FIRST_NATIVE") < text.indexOf("实验报告 14:00"));
    assertTrue(text.indexOf("实验报告 14:00") < text.indexOf("LAST_NATIVE"));
    assertFalse(text.contains("[x"));
  }

  @Test
  public void scannedTimetableKeepsCoordinatesAndNativePages() throws Exception {
    String table = TimetableAi.decode(app, pdf());
    assertEquals(1, Reader.calls);
    assertTrue(table.contains("FIRST_NATIVE"));
    assertTrue(table.contains("LAST_NATIVE"));
    assertTrue(table.contains("[x30 y190] 实验报告 14:00"));
    assertFalse(TimetableAi.request("test", table).toString().contains("张三"));
  }

  @Test
  public void engineFailureDoesNotSilentlyDropAScanOrSendIt() throws Exception {
    Reader.fail = true;
    byte[] mixed = pdf();
    assertThrows(LocalOcr.Failure.class, () -> StudyFiles.decode(app, mixed));
    assertTrue(Reader.last.isRecycled());
    assertTrue(ModelTransport.requests.isEmpty());
  }

  @Test
  public void splitPhoneAndUnlocatedMatchesCannotLeaveVisiblePixels() {
    Bitmap bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(Color.WHITE);
    LocalOcr.cover(
        bitmap,
        Arrays.asList(
            new LocalOcr.Line("13800", new Rect(30, 30, 160, 60)),
            new LocalOcr.Line("001234", new Rect(165, 30, 355, 60))),
        "");
    assertEquals(Color.BLACK, bitmap.getPixel(70, 40));
    assertEquals(Color.BLACK, bitmap.getPixel(250, 40));
    assertEquals(Color.WHITE, bitmap.getPixel(230, 310));
    LocalOcr.cover(bitmap, Collections.singletonList(new LocalOcr.Line("张三", null)), "");
    assertEquals(Color.BLACK, bitmap.getPixel(230, 310));
  }

  @Test
  public void pageLimitIsCheckedBeforeRendering() throws Exception {
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    try (PDDocument doc = new PDDocument()) {
      for (int i = 0; i < 31; i++) doc.addPage(new PDPage());
      doc.save(data);
    }
    assertThrows(IllegalArgumentException.class, () -> StudyFiles.decode(app, data.toByteArray()));
    assertThrows(IllegalArgumentException.class, () -> TimetableAi.decode(app, data.toByteArray()));
    assertEquals(0, Reader.calls);
  }

  private void pick(MainActivity a, int request, byte[] bytes) {
    Uri uri = Uri.parse("content://local/ocr-" + request);
    shadowOf(a.getContentResolver()).registerInputStream(uri, new ByteArrayInputStream(bytes));
    a.onActivityResult(request, Activity.RESULT_OK, new Intent().setData(uri));
  }

  private AlertDialog preview() throws Exception {
    until(
        "缺少本机文字预览",
        () -> {
          AlertDialog d = getLatestAlertDialog();
          return d != null
              && d.isShowing()
              && !all(d.getWindow().getDecorView(), EditText.class).isEmpty();
        });
    return getLatestAlertDialog();
  }

  @Test
  public void localPdfRecognitionRequiresNoModelAndKeepsDraft() throws Exception {
    new Settings(app).set("modelConfig", "");
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      var a = screen.get();
      until("未载入", () -> a.findViewById(R.id.addAttachment).isEnabled());
      EditText composer = a.findViewById(R.id.composer);
      composer.setText("我的草稿");
      a.findViewById(R.id.addAttachment).performClick();
      a.findViewById(R.id.pickOcr).performClick();
      Intent picker = shadowOf(a).getNextStartedActivity();
      assertArrayEquals(
          new String[] {"image/*", "application/pdf"},
          picker.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
      pick(a, ChatAttachment.OCR, pdf());
      AlertDialog d = preview();
      EditText editor = all(d.getWindow().getDecorView(), EditText.class).get(0);
      String masked = editor.getText().toString();
      assertTrue(masked.contains("实验报告 14:00"));
      for (String secret : new String[] {"张三", "张 三", "0000", "私密代号"})
        assertFalse(secret, masked.contains(secret));
      editor.setText("校对后的结果");
      d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      assertEquals("我的草稿\n校对后的结果", composer.getText().toString());
      assertTrue(ModelTransport.requests.isEmpty());
    }
  }

  @Test
  public void textOnlyDetachesTheImageBeforeSending() throws Exception {
    try (var screen = Robolectric.buildActivity(MainActivity.class).setup()) {
      var a = screen.get();
      until("未载入", () -> a.findViewById(R.id.addAttachment).isEnabled());
      pick(a, ChatAttachment.IMAGE, jpeg());
      until("没有图片", () -> a.findViewById(R.id.imageTray).getVisibility() == View.VISIBLE);
      a.findViewById(R.id.extractImage).performClick();
      preview().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      assertEquals(View.GONE, a.findViewById(R.id.imageTray).getVisibility());
      assertTrue(ModelTransport.requests.isEmpty());
      ModelTransport.replies.add("{\"reply\":\"收到\",\"intent\":\"chat\"}");
      a.findViewById(R.id.sendMessage).performClick();
      until(
          "模型请求未完成",
          () -> !ModelTransport.requests.isEmpty() && a.findViewById(R.id.sendMessage).isEnabled());
      String request = ModelTransport.requests.get(0).toString();
      assertTrue(request.contains("实验报告 14:00"));
      for (String term : new String[] {"image_url", "base64", "张三", "私密代号", "0000 1234"})
        assertFalse(term, request.contains(term));
    }
  }
}
