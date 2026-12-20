package cn.unipilot.app;

import android.graphics.*;
import cn.unipilot.core.PrivacyFilter;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.*;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

/** One worker-thread recognizer per image or document. The model is bundled in the APK. */
final class LocalOcr implements AutoCloseable {
  private TextRecognizer client;

  static final class Failure extends IOException {
    Failure() {
      super("本机文字识别失败，未发送。请换用清晰的图片或文字版 PDF。");
    }
  }

  static final class Line {
    private static final Pattern SPACES =
        Pattern.compile("(?<=\\p{IsHan})[ \\u3000]+(?=\\p{IsHan})");
    final String text;
    final Rect bounds;

    Line(String text, Rect bounds) {
      this.text = SPACES.matcher(text.trim()).replaceAll("");
      this.bounds = bounds;
    }
  }

  List<Line> recognize(Bitmap input) throws Failure {
    if (input.getWidth() < 32 || input.getHeight() < 32) throw new Failure();
    try {
      if (client == null)
        client = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
      Text result = Tasks.await(client.process(InputImage.fromBitmap(input, 0)));
      List<Line> lines = new ArrayList<>();
      for (Text.TextBlock block : result.getTextBlocks())
        for (Text.Line line : block.getLines())
          if (!line.getText().trim().isEmpty())
            lines.add(new Line(line.getText(), line.getBoundingBox()));
      return lines;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Failure();
    } catch (ExecutionException | RuntimeException | LinkageError e) {
      throw new Failure();
    }
  }

  static String text(List<Line> lines, boolean coordinates) {
    StringBuilder out = new StringBuilder();
    for (Line line : lines) {
      if (coordinates && line.bounds != null)
        out.append("[x").append(line.bounds.left).append(" y").append(line.bounds.top).append("] ");
      out.append(line.text).append('\n');
    }
    return out.toString().trim();
  }

  private static boolean sensitive(String value, Pattern custom) {
    return !PrivacyFilter.mask(value).equals(value)
        || custom != null && custom.matcher(value).find();
  }

  /**
   * Paint the complete matching line into the actual outbound bitmap, including a safety margin.
   */
  static void cover(Bitmap target, List<Line> lines, String terms) {
    Canvas canvas = new Canvas(target);
    Paint black = new Paint();
    black.setColor(Color.BLACK);
    Pattern custom = PrivateTerms.pattern(terms);
    boolean[] hide = new boolean[lines.size()];
    for (int i = 0; i < lines.size(); i++) hide[i] = sensitive(lines.get(i).text, custom);
    // OCR sometimes puts a field label and its value, or two groups of digits, in separate boxes.
    for (int i = 1; i < lines.size(); i++) {
      String left = lines.get(i - 1).text, right = lines.get(i).text;
      if ((left.matches(".*(?:姓名|联系人|住址|家庭地址|学号|手机|电话)[:：]?")
              || left.matches(".*[0-9]{2,}$") && right.matches("^[0-9]{2,}.*"))
          && sensitive(left + right, custom)) hide[i - 1] = hide[i] = true;
    }
    Rect image = new Rect(0, 0, target.getWidth(), target.getHeight());
    for (int i = 0; i < lines.size(); i++) {
      if (!hide[i]) continue;
      Rect r = lines.get(i).bounds;
      if (r == null || r.isEmpty() || !Rect.intersects(r, image)) {
        // If we can't locate a sensitive match, no unmasked pixels should be sent.
        canvas.drawColor(Color.BLACK);
        return;
      }
      int margin = Math.max(4, r.height() / 6);
      canvas.drawRect(r.left - margin, r.top - margin, r.right + margin, r.bottom + margin, black);
    }
  }

  @Override
  public void close() {
    if (client != null) client.close();
  }
}
