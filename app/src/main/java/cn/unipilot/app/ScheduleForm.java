package cn.unipilot.app;

import android.app.*;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.*;
import android.view.View;
import android.widget.*;
import cn.unipilot.core.Model.*;
import cn.unipilot.core.Time;
import java.time.LocalDateTime;
import java.util.*;

/** Shared editable fields for a proposal and an existing calendar entry. */
// Created with a draft in code; this form is never inflated from XML.
@android.annotation.SuppressLint("ViewConstructor")
final class ScheduleForm extends LinearLayout {
  static final String TITLE = "日程名称",
      START = "开始时间",
      END = "结束时间",
      DEADLINE = "截止时间（可选）",
      LOCATION = "地点（可选）",
      LEAD = "提前提醒（分钟）";
  private final boolean reminderEnabled;

  static final class Draft {
    final Event original;
    boolean expanded;
    final Map<String, String> values = new LinkedHashMap<>();

    Draft(Event event) {
      original = event.copy();
      values.put(TITLE, event.title);
      values.put(START, Time.format(event.start));
      values.put(END, Time.format(event.end));
      values.put(
          DEADLINE,
          event.origin == null || event.origin.deadline == 0
              ? ""
              : Time.format(event.origin.deadline));
      values.put(LOCATION, event.location == null ? "" : event.location);
      values.put(LEAD, Integer.toString(event.origin == null ? 0 : event.origin.lead));
    }

    Event read() {
      Event e = original.copy();
      e.title = values.get(TITLE).trim();
      e.location = values.get(LOCATION).trim();
      e.start = date(START);
      e.end = date(END);
      if (e.origin == null) e.origin = new Origin();
      e.origin.deadline = values.get(DEADLINE).trim().isEmpty() ? 0 : date(DEADLINE);
      try {
        e.origin.lead = Integer.parseInt(values.get(LEAD).trim());
      } catch (NumberFormatException ex) {
        throw new IllegalArgumentException("提醒提前量请填写 0 至 180 的整数");
      }
      e.validate();
      if (e.origin.lead < 0 || e.origin.lead > 180)
        throw new IllegalArgumentException("提醒提前量须为 0 至 180 分钟");
      if (e.origin.deadline > 0 && e.end > e.origin.deadline)
        throw new IllegalArgumentException("结束时间不能晚于截止时间");
      return e;
    }

    private long date(String label) {
      try {
        return Time.parse(values.get(label));
      } catch (RuntimeException ex) {
        throw new IllegalArgumentException(label + "请使用 yyyy-MM-dd HH:mm 格式，或点击选择");
      }
    }
  }

  ScheduleForm(Context context, Draft draft, boolean enabled, boolean reminderEnabled) {
    super(context);
    this.reminderEnabled = reminderEnabled;
    setOrientation(VERTICAL);
    int pad = dp(14);
    setPadding(pad, pad, pad, pad);
    GradientDrawable background = new GradientDrawable();
    background.setColor(Color.WHITE);
    background.setCornerRadius(dp(14));
    background.setStroke(dp(1), Color.rgb(211, 227, 212));
    setBackground(background);
    for (String label : draft.values.keySet()) {
      TextView title = new TextView(context);
      title.setText(
          label.equals(DEADLINE)
                  && draft.original.origin != null
                  && draft.original.origin.projectTask
              ? "子任务截止时间"
              : label);
      title.setTextSize(12);
      title.setTextColor(Color.rgb(63, 99, 77));
      addView(title);
      LinearLayout row = new LinearLayout(context);
      row.setGravity(android.view.Gravity.CENTER_VERTICAL);
      addView(row, new LayoutParams(-1, -2));
      EditText input = new EditText(context);
      input.setSingleLine(true);
      input.setTextSize(16);
      input.setTextColor(Color.rgb(22, 60, 47));
      input.setContentDescription(label);
      input.setSaveEnabled(false);
      input.setText(draft.values.get(label));
      input.setEnabled(enabled && (!label.equals(LEAD) || reminderEnabled));
      boolean date = label.equals(START) || label.equals(END) || label.equals(DEADLINE);
      input.setInputType(
          label.equals(LEAD)
              ? android.text.InputType.TYPE_CLASS_NUMBER
              : android.text.InputType.TYPE_CLASS_TEXT
                  | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
      input.setHint(date ? "yyyy-MM-dd HH:mm" : label);
      row.addView(input, new LayoutParams(0, dp(50), 1));
      input.addTextChangedListener(
          new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            public void onTextChanged(CharSequence s, int start, int before, int count) {
              draft.values.put(label, s.toString());
            }

            public void afterTextChanged(Editable s) {}
          });
      if (date) {
        Button pick = new Button(context);
        pick.setText("选择");
        pick.setAllCaps(false);
        pick.setContentDescription("选择" + label);
        pick.setEnabled(enabled);
        row.addView(pick, new LayoutParams(dp(66), dp(48)));
        pick.setOnClickListener(v -> pick(input, draft.original.start));
      }
    }
    TextView note = new TextView(context);
    note.setText(
        !reminderEnabled
            ? "此日程未设置提醒，修改后仍不提醒。"
            : draft.original.origin != null
                    && Boolean.TRUE.equals(draft.original.origin.beforeStart)
                ? "时间按北京时间。提醒提前量从开始时间倒推。"
                : "时间按北京时间。提醒提前量从出发时间倒推。");
    note.setTextSize(12);
    note.setTextColor(Color.GRAY);
    addView(note);
    if (draft.original.origin != null && draft.original.origin.weather) {
      TextView weather = new TextView(context);
      weather.setText(
          context.getString(R.string.schedule_weather_note, draft.original.origin.city));
      weather.setTextSize(12);
      weather.setTextColor(Color.GRAY);
      addView(weather);
    }
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  static void pick(EditText input, long fallback) {
    LocalDateTime initial;
    try {
      initial = LocalDateTime.parse(input.getText().toString().trim(), Time.INPUT);
    } catch (RuntimeException ex) {
      initial = LocalDateTime.parse(Time.format(fallback), Time.INPUT);
    }
    final LocalDateTime before = initial;
    new DatePickerDialog(
            input.getContext(),
            (date, y, m, d) ->
                new TimePickerDialog(
                        input.getContext(),
                        (time, h, min) ->
                            input.setText(LocalDateTime.of(y, m + 1, d, h, min).format(Time.INPUT)),
                        before.getHour(),
                        before.getMinute(),
                        true)
                    .show(),
            before.getYear(),
            before.getMonthValue() - 1,
            before.getDayOfMonth())
        .show();
  }

  void editable(boolean enabled) {
    enable(this, enabled);
  }

  private void enable(View root, boolean enabled) {
    root.setEnabled(enabled && (!LEAD.equals(root.getContentDescription()) || reminderEnabled));
    if (root instanceof android.view.ViewGroup) {
      android.view.ViewGroup group = (android.view.ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) enable(group.getChildAt(i), enabled);
    }
  }
}
