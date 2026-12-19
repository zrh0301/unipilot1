package cn.unipilot.app;

import android.content.Context;
import android.net.Uri;
import android.util.Xml;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import org.xmlpull.v1.XmlPullParser;

final class StudyFiles {
  private StudyFiles() {}

  static final class Text {
    final String content, source;

    Text(String s, String kind) {
      content = s.replace("\u0000", "").trim();
      source = kind;
      if (content.isEmpty()) throw new IllegalArgumentException("没有读到文字。扫描件请先转成文字，或直接输入必要内容");
      if (content.length() > 300000) throw new IllegalArgumentException("文字过多，请选择较短的文件");
    }
  }

  static String name(Context context, Uri uri) {
    try (android.database.Cursor cursor =
        context
            .getContentResolver()
            .query(
                uri,
                new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                null,
                null,
                null)) {
      if (cursor != null && cursor.moveToFirst()) {
        String name = cursor.getString(0);
        if (name != null && !name.trim().isEmpty())
          return name.replaceAll("[\\r\\n\\t]", " ").substring(0, Math.min(120, name.length()));
      }
    } catch (RuntimeException ignored) {
      // Some document providers omit a display name.
    }
    return "任务文件";
  }

  static Text load(Context context, Uri uri) throws Exception {
    if (uri == null || !"content".equals(uri.getScheme()))
      throw new IllegalArgumentException("请通过系统文件选择器打开文件");
    try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
      if (stream == null) throw new IOException("没有读到文件");
      return decode(context, read(stream, 8 * 1024 * 1024));
    }
  }

  static byte[] read(InputStream stream, int limit) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    int count;
    while ((count = stream.read(buf)) != -1) {
      if (bytes.size() + count > limit) throw new IOException("文件太大，请选取较小的文件或必要段落");
      bytes.write(buf, 0, count);
    }
    return bytes.toByteArray();
  }

  static Text decode(Context c, byte[] bytes) throws Exception {
    String signature = new String(bytes, 0, Math.min(bytes.length, 8), StandardCharsets.US_ASCII);
    if (signature.startsWith("%PDF-")) {
      PDFBoxResourceLoader.init(c.getApplicationContext());
      try (PDDocument pdf = PDDocument.load(bytes)) {
        if (pdf.isEncrypted() || pdf.getNumberOfPages() > 30)
          throw new IllegalArgumentException("请使用不加密、30 页以内的文字版 PDF");
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        return new Text(stripper.getText(pdf), "PDF 文件");
      } catch (IOException | NoClassDefFoundError failure) {
        throw new IOException("无法提取 PDF，请使用未加密的文字版 PDF 或粘贴原文");
      }
    }
    if (signature.startsWith("PK")) {
      try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
        int remaining = 12000000;
        for (int i = 0; i < 256; i++) {
          ZipEntry entry = zip.getNextEntry();
          if (entry == null) break;
          boolean body = "word/document.xml".equals(entry.getName());
          byte[] part = read(zip, Math.min(remaining, body ? 2000000 : 12000000));
          remaining -= part.length;
          if (!body) continue;
          XmlPullParser parser = Xml.newPullParser();
          parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
          parser.setInput(new ByteArrayInputStream(part), "UTF-8");
          StringBuilder text = new StringBuilder();
          for (int token = parser.getEventType();
              token != XmlPullParser.END_DOCUMENT;
              token = parser.next()) {
            if (token == XmlPullParser.START_TAG && "t".equals(parser.getName()))
              text.append(parser.nextText());
            if (token == XmlPullParser.END_TAG && "p".equals(parser.getName())) text.append("\n");
            if (text.length() > 300000) throw new IOException("文档过长，请分批导入");
          }
          return new Text(text.toString(), "Word 文档");
        }
      }
      throw new IllegalArgumentException("请选择 DOCX 文件，旧版 DOC 请先转存");
    }
    String s = new String(bytes, StandardCharsets.UTF_8);
    if (s.indexOf('\uFFFD') >= 0 || s.indexOf('\u0000') >= 0)
      throw new IllegalArgumentException("请使用 UTF-8 文字、ICS、PDF 或 DOCX");
    return new Text(s, s.contains("BEGIN:VCALENDAR") ? "ICS 课表" : "文本文件");
  }
}
