package cn.unipilot.app;

import android.content.Context;
import android.graphics.Bitmap;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.rendering.PDFRenderer;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import java.io.IOException;
import java.util.*;

/** Keep native text and table geometry. Render only pages that need recognition, one at a time. */
final class PdfPages {
  private PdfPages() {}

  static String read(Context context, byte[] data, boolean timetable) throws IOException {
    return read(context, data, timetable, (page, total) -> {});
  }

  static String read(
      Context context,
      byte[] data,
      boolean timetable,
      java.util.function.BiConsumer<Integer, Integer> progress)
      throws IOException {
    PDFBoxResourceLoader.init(context.getApplicationContext());
    int limit = timetable ? 6 : 30;
    try (PDDocument document = PDDocument.load(data);
        LocalOcr ocr = new LocalOcr()) {
      int count = document.getNumberOfPages();
      if (document.isEncrypted() || count > limit)
        throw new IllegalArgumentException("请使用未加密、" + limit + " 页以内的 PDF。");
      PDFRenderer renderer = new PDFRenderer(document);
      renderer.setSubsamplingAllowed(true);
      TimetableAi.Layout layout = timetable ? new TimetableAi.Layout() : null;
      PDFTextStripper stripper = timetable ? layout : new PDFTextStripper();
      stripper.setSortByPosition(true);
      StringBuilder text = new StringBuilder();
      boolean found = false;
      for (int n = 1; n <= count; n++) {
        if (Thread.currentThread().isInterrupted()) throw new LocalOcr.Failure();
        progress.accept(n, count);
        PDPage page = document.getPage(n - 1);
        if (!page.hasContents()) continue;
        if (layout != null) layout.clear();
        stripper.setStartPage(n);
        stripper.setEndPage(n);
        String plain = stripper.getText(document).replace("\u0000", "").trim();
        String part = "";
        // A page number or a short heading is not a reliable text layer for a scan.
        if (plain.isEmpty() || plain.contains("\uFFFD") || plain.length() < 80 && hasImage(page))
          part = scan(renderer, page, n, ocr, timetable);
        if (part.isEmpty() && !plain.isEmpty())
          part = layout == null ? plain : layout.grouped(page);
        if (part.isEmpty()) {
          text.append("[第 ").append(n).append(" 页未识别到文字，请人工核对]\n");
          continue;
        }
        found = true;
        if (count > 1) text.append("[第 ").append(n).append(" 页]\n");
        text.append(part).append('\n');
        if (text.length() > (timetable ? 60000 : 300000))
          throw new IllegalArgumentException("PDF 文字过多，请按页拆分后导入。");
      }
      if (!found) throw new IllegalArgumentException("没有识别到 PDF 文字，请检查页面是否空白或模糊。");
      return text.toString().trim();
    } catch (LocalOcr.Failure e) {
      throw e;
    } catch (IOException | NoClassDefFoundError e) {
      throw new IOException("无法读取 PDF，请检查文件是否损坏或加密，或改用清晰截图。");
    }
  }

  private static boolean hasImage(PDPage page) {
    PDResources resources = page.getResources();
    if (resources != null)
      for (COSName name : resources.getXObjectNames())
        if (resources.isImageXObject(name)) return true;
    return false;
  }

  private static String scan(
      PDFRenderer renderer, PDPage page, int n, LocalOcr ocr, boolean timetable)
      throws IOException {
    PDRectangle crop = page.getCropBox();
    float longest = Math.max(crop.getWidth(), crop.getHeight());
    if (!Float.isFinite(longest) || Math.min(crop.getWidth(), crop.getHeight()) <= 0)
      throw new IllegalArgumentException("第 " + n + " 页的尺寸异常，请改用截图。");
    Bitmap pageImage = renderer.renderImage(n - 1, Math.min(4f, 2048f / longest));
    try {
      List<LocalOcr.Line> lines = ocr.recognize(pageImage);
      String result = LocalOcr.text(lines, timetable);
      return timetable && !result.isEmpty() ? "[扫描课表，星期与节次请人工核对]\n" + result : result;
    } finally {
      if (!Thread.currentThread().isInterrupted()) pageImage.recycle();
    }
  }
}
