package cn.unipilot.app;

import static org.junit.Assert.*;

import android.content.Context;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class StudyFilesTest {
  @Test
  public void docxReadsOnlySelectedBodyAndKeepsParagraphs() throws Exception {
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(file)) {
      zip.putNextEntry(new ZipEntry("docProps/core.xml"));
      zip.write("私有作者信息".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("word/document.xml"));
      zip.write(
          ("<w:document"
               + " xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>"
               + "<w:p><w:r><w:t>需求分析</w:t></w:r></w:p><w:p><w:r><w:t>实验报告</w:t></w:r></w:p></w:body></w:document>")
              .getBytes(StandardCharsets.UTF_8));
    }
    assertEquals(
        "需求分析\n实验报告",
        StudyFiles.decode(RuntimeEnvironment.getApplication(), file.toByteArray()).content);
  }

  @Test
  public void realTextPdfRoundTripAndBlankPageNeedsHumanInput() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    PDFBoxResourceLoader.init(context);
    try (PDDocument doc = new PDDocument()) {
      PDPage page = new PDPage();
      doc.addPage(page);
      ByteArrayOutputStream blank = new ByteArrayOutputStream();
      doc.save(blank);
      assertThrows(
          IllegalArgumentException.class, () -> StudyFiles.decode(context, blank.toByteArray()));
      try (PDPageContentStream writer = new PDPageContentStream(doc, page)) {
        writer.beginText();
        writer.setFont(PDType1Font.HELVETICA, 12);
        writer.newLineAtOffset(50, 500);
        writer.showText("Lab 2027-01-15 18:00");
        writer.endText();
      }
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      doc.save(bytes);
      assertEquals("Lab 2027-01-15 18:00", StudyFiles.decode(context, bytes.toByteArray()).content);
    }
  }

  @Test
  public void modelReceivesOnlyReviewedExcerptAndBaseUrlNormalizes() {
    String base = "https://example.org/compatible-mode/v1";
    assertEquals(base + "/chat/completions", StudyCloud.endpoint(base + "/"));
    assertEquals(base + "/chat/completions", StudyCloud.endpoint(base + "/chat/completions"));
    assertThrows(IllegalArgumentException.class, () -> StudyCloud.endpoint("http://example.org/"));
    assertEquals(
        "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions",
        StudyCloud.endpoint("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"));
    com.google.gson.JsonObject req = StudyCloud.body("test", "完成实验报告");
    assertEquals(2, req.getAsJsonArray("messages").size());
    assertEquals(
        "完成实验报告",
        req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString());
    assertFalse(req.has("tools"));
  }
}
