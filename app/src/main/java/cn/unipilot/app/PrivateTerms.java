package cn.unipilot.app;

import android.app.*;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.regex.Pattern;

/** Literal user-defined masks for aliases, unlabelled names and private locations. */
final class PrivateTerms {
  static final String KEY = "private-terms-v1";

  static String hide(String value, String terms) {
    Pattern custom = pattern(terms);
    return custom == null ? value : custom.matcher(value).replaceAll("【隐藏】");
  }

  static Pattern pattern(String terms) {
    if (terms.isEmpty()) return null;
    // Scan once so terms cannot expand the placeholder introduced by another match.
    String alternatives =
        Arrays.stream(terms.split("\n"))
            .map(String::trim)
            .filter(word -> !word.isEmpty())
            .distinct()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote)
            .collect(java.util.stream.Collectors.joining("|"));
    return alternatives.isEmpty() ? null : Pattern.compile(alternatives);
  }

  static void edit(MainActivity a) {
    Settings settings = new Settings(a);
    UniPilotApp.IO.execute(
        () -> {
          try {
            String terms = settings.get(KEY);
            a.runOnUiThread(
                () -> {
                  if (a.isDestroyed() || a.isFinishing()) return;
                  EditText field = new EditText(a);
                  field.setInputType(
                      InputType.TYPE_CLASS_TEXT
                          | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                          | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                  field.setImeOptions(
                      android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
                  field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(1000)});
                  field.setMinLines(4);
                  field.setMaxLines(7);
                  field.setSaveEnabled(false);
                  field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                  field.setHint("每行一个，例如昵称、宿舍名");
                  field.setText(terms);
                  AlertDialog d =
                      new AlertDialog.Builder(a)
                          .setTitle("本机隐私词")
                          .setMessage(
                              "原词仅加密保存在本机。发送给模型时按原样匹配，同行地点含这些词时禁止发布。图片会遮盖匹配的文字行，请手动补涂遗漏。清空后保存可删除。")
                          .setView(field)
                          .setNegativeButton("取消", null)
                          .setPositiveButton(
                              "保存",
                              (dialog, i) -> {
                                String updated = field.getText().toString().trim();
                                UniPilotApp.IO.execute(
                                    () -> {
                                      try {
                                        settings.set(KEY, updated);
                                        a.runOnUiThread(() -> a.toast("本机隐私词已更新"));
                                      } catch (Exception error) {
                                        a.runOnUiThread(() -> a.toast("未能保存隐私词"));
                                      }
                                    });
                              })
                          .create();
                  d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                  d.show();
                });
          } catch (Exception ex) {
            a.runOnUiThread(() -> a.toast("无法读取隐私词"));
          }
        });
  }

  private PrivateTerms() {}
}
