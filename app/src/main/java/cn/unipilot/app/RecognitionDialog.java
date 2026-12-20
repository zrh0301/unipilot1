package cn.unipilot.app;

import android.app.*;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import cn.unipilot.core.PrivacyFilter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.function.BiPredicate;

/** Local preview: users can correct recognition errors without configuring or calling a model. */
final class RecognitionDialog {
  private RecognitionDialog() {}

  static void open(
      MainActivity activity,
      Uri uri,
      ChatAttachment.Picture picture,
      BiPredicate<String, Boolean> use) {
    AlertDialog progress =
        new AlertDialog.Builder(activity)
            .setMessage("正在本机识别文字，扫描 PDF 将逐页处理…")
            .setNegativeButton("取消", null)
            .show();
    var work =
        UniPilotApp.WORK.submit(
            () -> {
              try {
                Context context = activity.getApplicationContext();
                String text = picture == null ? read(context, uri) : recognize(picture.image);
                if (text.isEmpty()) throw new IllegalArgumentException("未识别到文字，请换一张方向正确、清晰的图片。");
                if (text.length() > 60000) throw new IllegalArgumentException("识别结果超过六万字，请分批导入。");
                String safe =
                    PrivateTerms.hide(
                        PrivacyFilter.mask(text), new Settings(context).get(PrivateTerms.KEY));
                activity.runOnUiThread(
                    () -> {
                      if (!progress.isShowing() || activity.isDestroyed() || activity.isFinishing())
                        return;
                      progress.dismiss();
                      preview(activity, safe, use);
                    });
              } catch (Exception e) {
                activity.runOnUiThread(
                    () -> {
                      if (!progress.isShowing() || activity.isDestroyed() || activity.isFinishing())
                        return;
                      progress.dismiss();
                      String message = e.getMessage();
                      activity.toast(
                          message != null && message.matches("^[一-龥].{0,90}")
                              ? message
                              : "识别失败，请重新选择图片或未加密的 PDF。");
                    });
              }
            });
    progress.setOnDismissListener(d -> work.cancel(true));
  }

  private static String read(Context context, Uri uri) throws Exception {
    if (uri == null || !"content".equals(uri.getScheme()))
      throw new IllegalArgumentException("请从文件选择器选择图片或 PDF。");
    byte[] data;
    try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
      if (stream == null) throw new IOException("文件不可用。");
      data = StudyFiles.read(stream, 16 * 1024 * 1024);
    }
    if (new String(data, 0, Math.min(data.length, 5), StandardCharsets.US_ASCII).equals("%PDF-")) {
      if (data.length > 8 * 1024 * 1024) throw new IOException("请选取 8 MiB 以内的 PDF。");
      return PdfPages.read(context, data, false);
    }
    Bitmap image = ChatAttachment.decodeBitmap(data);
    try {
      return recognize(image);
    } finally {
      if (!Thread.currentThread().isInterrupted()) image.recycle();
    }
  }

  private static String recognize(Bitmap source) throws IOException {
    try (LocalOcr ocr = new LocalOcr()) {
      return LocalOcr.text(ocr.recognize(source), false);
    }
  }

  private static void preview(MainActivity a, String safe, BiPredicate<String, Boolean> use) {
    EditText editor = new EditText(a);
    editor.setContentDescription("识别结果");
    editor.setSaveEnabled(false);
    editor.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    editor.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    editor.setMinLines(4);
    editor.setMaxLines(12);
    editor.setGravity(Gravity.TOP | Gravity.START);
    editor.setText(safe);
    AlertDialog dialog =
        new AlertDialog.Builder(a)
            .setTitle("核对识别文字")
            .setMessage(
                "仅在手机上识别并脱敏，请校对错字、日期和隐私。放入输入框可继续编辑，作为资料会将文字发给模型，命中隐私规则时会提示核对。两种方式都不附带原图或 PDF。")
            .setView(editor)
            .setNegativeButton("取消", null)
            .setNeutralButton("作为资料", null)
            .setPositiveButton("放入输入框", null)
            .create();
    dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    dialog.show();
    for (int button : new int[] {AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_POSITIVE}) {
      dialog
          .getButton(button)
          .setOnClickListener(
              v -> {
                String text = editor.getText().toString().trim();
                if (text.isEmpty() || text.length() > 60000) {
                  a.toast("请保留 1 至 60000 字。");
                  return;
                }
                if (use.test(text, button == AlertDialog.BUTTON_NEUTRAL)) dialog.dismiss();
              });
    }
  }
}
