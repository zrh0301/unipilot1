package cn.unipilot.app;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.Secretary;
import java.util.*;

/** The file is local until the user selects passages and approves the editable excerpt. */
final class ExcerptDialog {
  private ExcerptDialog() {}

  static List<String> passages(String text) {
    List<String> result = new ArrayList<>();
    StringBuilder part = new StringBuilder();
    for (String paragraph : text.split("\\r?\\n")) {
      String line = paragraph.trim();
      if (line.isEmpty()) {
        flush(result, part);
        continue;
      }
      if (part.length() + line.length() > 700 || line.matches("^\\[第 \\d+ 页\\].*"))
        flush(result, part);
      for (int offset = 0; offset < line.length(); ) {
        int end = Math.min(offset + 700, line.length());
        if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end--;
        if (part.length() > 0) part.append('\n');
        part.append(line, offset, end);
        offset = end;
        if (end < line.length()) flush(result, part);
      }
    }
    flush(result, part);
    return result;
  }

  private static void flush(List<String> result, StringBuilder part) {
    if (part.length() > 0) result.add(part.toString());
    part.setLength(0);
  }

  static void open(MainActivity a, SecretaryController c) {
    Secretary.Document document = c.memory.staged;
    if (document == null || c.busy) return;
    List<String> parts = passages(document.content);
    String[] labels = new String[parts.size()];
    for (int i = 0; i < parts.size(); i++) {
      String s = parts.get(i);
      labels[i] = (i + 1) + " · " + (s.length() > 94 ? s.substring(0, 94) + "…" : s);
    }
    boolean[] chosen = new boolean[parts.size()];
    AlertDialog picker =
        new AlertDialog.Builder(a)
            .setTitle("选择要交给秘书的段落")
            .setMultiChoiceItems(labels, chosen, (d, n, on) -> chosen[n] = on)
            .setPositiveButton("核对文字", null)
            .setNegativeButton("稍后", null)
            .create();
    picker.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    picker.show();
    picker
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              List<String> selected = new ArrayList<>();
              for (int i = 0; i < chosen.length; i++) if (chosen[i]) selected.add(parts.get(i));
              String content = String.join("\n\n", selected);
              if (content.isEmpty()) {
                a.toast("先勾选需要的段落。");
                return;
              }
              if (content.length() > 60000) {
                a.toast("一次最多六万字，请少选一些。");
                return;
              }
              EditText input = new EditText(a);
              input.setInputType(
                  InputType.TYPE_CLASS_TEXT
                      | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                      | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
              input.setImeOptions(
                  android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
              input.setSaveEnabled(false);
              input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
              input.setText(content);
              input.setMaxLines(12);
              input.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(8));
              AlertDialog review =
                  new AlertDialog.Builder(a)
                      .setTitle("核对选段 · 可删改")
                      .setMessage("只把这里的文字作为本次附件，仍会带上对话上下文。请删去遗漏的隐私信息。")
                      .setView(input)
                      .setNegativeButton("返回选择", null)
                      .setPositiveButton("发送选段", null)
                      .create();
              review.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
              review.show();
              review
                  .getButton(AlertDialog.BUTTON_POSITIVE)
                  .setOnClickListener(
                      b -> {
                        String value = input.getText().toString().trim();
                        if (value.isEmpty() || value.length() > 60000) {
                          a.toast("请保留 1 到 60000 个字。");
                          return;
                        }
                        if (c.memory.staged != document || c.busy) {
                          a.toast("文件已变化，请重新打开。");
                          return;
                        }
                        review.dismiss();
                        picker.dismiss();
                        c.submitExcerpt(value);
                      });
            });
  }
}
