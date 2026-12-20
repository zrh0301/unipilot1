package cn.unipilot.app;

import static org.junit.Assert.*;

import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import androidx.test.platform.app.InstrumentationRegistry;
import cn.unipilot.core.PrivacyFilter;
import java.io.ByteArrayOutputStream;
import org.junit.Test;

/** Run on an Android device with airplane mode enabled. No external fixtures or model key. */
public class LocalOcrDeviceTest {
  @Test
  public void bundledChineseReaderRecognizesImageAndImageOnlyPdf() throws Exception {
    Bitmap image = Bitmap.createBitmap(1200, 480, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(image);
    canvas.drawColor(Color.WHITE);
    Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    paint.setTextSize(80);
    paint.setColor(Color.BLACK);
    canvas.drawText("实验报告", 90, 150, paint);
    canvas.drawText("13800001234", 90, 320, paint);
    try (LocalOcr ocr = new LocalOcr()) {
      var lines = ocr.recognize(image);
      check(LocalOcr.text(lines, false));
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      PdfDocument pdf = new PdfDocument();
      try {
        var page = pdf.startPage(new PdfDocument.PageInfo.Builder(600, 240, 1).create());
        page.getCanvas().drawBitmap(image, null, new Rect(0, 0, 600, 240), null);
        pdf.finishPage(page);
        pdf.writeTo(bytes);
      } finally {
        pdf.close();
      }
      check(
          PdfPages.read(
              InstrumentationRegistry.getInstrumentation().getTargetContext(),
              bytes.toByteArray(),
              false));
      LocalOcr.cover(image, lines, "");
      assertEquals(Color.BLACK, image.getPixel(280, 280));
    } finally {
      image.recycle();
    }
  }

  private void check(String raw) {
    assertTrue(raw.replaceAll("\\s", "").contains("13800001234"));
    String safe = PrivacyFilter.mask(raw);
    assertTrue(safe.contains("实验报告"));
    assertTrue(safe.contains("【号码】"));
  }
}
