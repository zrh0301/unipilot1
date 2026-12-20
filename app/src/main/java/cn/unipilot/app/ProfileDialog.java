package cn.unipilot.app;

import android.app.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.SecretaryProfile;

final class ProfileDialog {
  private ProfileDialog() {}

  private static EditText field(
      MainActivity a, LinearLayout box, String label, String text, boolean lines) {
    a.text(box, label, 14, a.green, true);
    EditText f = new EditText(a);
    f.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            | (lines ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
    f.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    f.setSaveEnabled(false);
    f.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    f.setText(text);
    f.setMinLines(lines ? 4 : 1);
    box.addView(f, -1, -2);
    return f;
  }

  private static Spinner options(
      MainActivity a, LinearLayout box, String label, String[] choices, int selected) {
    a.text(box, label, 14, a.green, true);
    Spinner picker = new Spinner(a);
    picker.setAdapter(
        new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, choices));
    picker.setSelection(selected);
    box.addView(picker, -1, a.dp(48));
    return picker;
  }

  static void open(MainActivity a, SecretaryController controller) {
    if (controller.busy || controller.loading) return;
    SecretaryProfile p = controller.profile;
    ScrollView scroll = new ScrollView(a);
    LinearLayout box = new LinearLayout(a);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(a.dp(22), a.dp(8), a.dp(22), a.dp(12));
    scroll.addView(box);
    a.text(box, "只在本机加密保存，清空聊天后仍保留。指定时间优先，偏好用于安排新草稿。", 14, a.ink, false);
    Spinner tone = options(a, box, "说话方式", new String[] {"自然", "简洁", "温和"}, p.tone);
    Spinner load =
        options(
            a,
            box,
            "每天分日任务总量（尽量控制）",
            new String[] {"1 小时", "2 小时", "3 小时", "4 小时", "5 小时", "6 小时"},
            p.dailyMinutes / 60 - 1);
    Spinner reserve =
        options(
            a,
            box,
            "考前机动时间（含已有日程）",
            new String[] {"不预留", "12 小时", "24 小时", "36 小时", "48 小时"},
            p.examBufferHours / 12);
    EditText start = field(a, box, "灵活安排从", SecretaryProfile.clock(p.first), false);
    EditText end = field(a, box, "到", SecretaryProfile.clock(p.last), false);
    EditText lead = field(a, box, "默认提前提醒（分钟）", Integer.toString(p.lead), false);
    EditText lines = field(a, box, "时间偏好和备忘 · 每行一条，删行即可忘记", p.lines(), true);
    lines.setHint("晚上读论文\n上午学数学\n目标是完成毕业设计");
    a.text(box, "也可以说“记住，我喜欢晚上读论文”。其他备忘只供查看，不作为排程规则。", 13, a.green, false);
    AlertDialog d =
        new AlertDialog.Builder(a)
            .setTitle("秘书对我的了解")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setNeutralButton("恢复默认", null)
            .setPositiveButton("保存", null)
            .create();
    d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    d.show();
    d.getButton(AlertDialog.BUTTON_NEUTRAL)
        .setOnClickListener(
            v -> {
              SecretaryProfile defaults = new SecretaryProfile();
              tone.setSelection(0);
              load.setSelection(defaults.dailyMinutes / 60 - 1);
              reserve.setSelection(defaults.examBufferHours / 12);
              start.setText(SecretaryProfile.clock(defaults.first));
              end.setText(SecretaryProfile.clock(defaults.last));
              lead.setText(String.format(java.util.Locale.ROOT, "%d", defaults.lead));
              lines.setText(defaults.lines());
            });
    d.getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              try {
                SecretaryProfile updated =
                    SecretaryProfile.edit(
                        start.getText().toString(),
                        end.getText().toString(),
                        lead.getText().toString().trim(),
                        lines.getText().toString());
                updated.tone = tone.getSelectedItemPosition();
                updated.dailyMinutes = (load.getSelectedItemPosition() + 1) * 60;
                updated.examBufferHours = reserve.getSelectedItemPosition() * 12;
                controller.saveProfile(updated, "");
                d.dismiss();
              } catch (IllegalArgumentException ex) {
                a.toast(ex.getMessage());
              }
            });
  }
}
