package cn.unipilot.app;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.*;
import com.google.gson.JsonParser;
import java.io.*;
import java.util.function.Consumer;
import org.vosk.Model;
import org.vosk.Recognizer;

/** One foreground dictation session. No recordings or partial transcripts are persisted. */
final class OfflineVoice {
  static final String ASSET = "vosk-model-small-cn-0.22";
  private static final int RATE = 16000;
  private final MainActivity activity;
  private final Consumer<String> insert;
  private final Runnable fallback;
  private volatile boolean cancelled, finished;
  private AlertDialog dialog;

  OfflineVoice(MainActivity activity, Consumer<String> insert, Runnable fallback) {
    this.activity = activity;
    this.insert = insert;
    this.fallback = fallback;
  }

  void start() {
    dialog =
        new AlertDialog.Builder(activity)
            .setTitle("离线中文输入")
            .setMessage("正在准备本机语音模型…")
            .setNegativeButton("取消", (d, w) -> cancel())
            .setPositiveButton("说完了", null)
            .setOnCancelListener(d -> cancel())
            .show();
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              finished = true;
              v.setEnabled(false);
              dialog.setMessage("正在整理文字…");
            });
    UniPilotApp.WORK.execute(this::record);
  }

  void cancel() {
    cancelled = true;
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
  }

  private void post(Runnable action) {
    activity.runOnUiThread(
        () -> {
          if (!cancelled && !activity.isDestroyed() && !activity.isFinishing()) action.run();
        });
  }

  private void record() {
    try {
      Context app = activity.getApplicationContext();
      String path = prepare(app);
      if (cancelled) return;
      StringBuilder result = new StringBuilder();
      try (Model model = new Model(path);
          Recognizer recognizer = new Recognizer(model, RATE)) {
        if (cancelled) return;
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) throw new IOException("请先允许麦克风权限");
        int min =
            AudioRecord.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new IOException("麦克风不可用");
        AudioRecord recorder =
            new AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(min, 12800));
        try {
          if (cancelled) return;
          recorder.startRecording();
          if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
            throw new IOException("录音未开始");
          post(
              () -> {
                dialog.setMessage("请开始说话，最长 60 秒。音频只在手机上处理。");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
              });
          short[] input = new short[3200];
          int count = 0;
          boolean autoStop =
              app.getSharedPreferences("voice", Context.MODE_PRIVATE).getBoolean("silence", true);
          int quiet = 0;
          while (!cancelled && !finished && count < RATE * 60) {
            int n = recorder.read(input, 0, input.length);
            if (n <= 0) throw new IOException("无法读取麦克风");
            count += n;
            if (cancelled) return;
            boolean segment = recognizer.acceptWaveForm(input, n);
            if (segment) result.append(words(recognizer.getResult(), "text"));
            String display =
                result.toString()
                    + (segment ? "" : words(recognizer.getPartialResult(), "partial"));
            if (autoStop
                && result.length() > 0
                && display.length() == result.length()
                && !segment) {
              quiet += n;
              if (quiet >= RATE * 2) break;
            } else quiet = 0;
            if (!display.isEmpty())
              post(
                  () -> {
                    if (!finished) dialog.setMessage(display);
                  });
          }
        } finally {
          if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) recorder.stop();
          recorder.release();
        }
        if (cancelled) return;
        result.append(words(recognizer.getFinalResult(), "text"));
      }
      post(
          () -> {
            dialog.dismiss();
            if (result.length() > 0) insert.accept(result.toString());
            else activity.toast("没有听清，请再说一次。");
          });
    } catch (Exception | LinkageError failure) {
      post(
          () -> {
            dialog.dismiss();
            new AlertDialog.Builder(activity)
                .setTitle("离线语音暂不可用")
                .setMessage("请检查麦克风权限、占用情况和手机存储空间。也可以选择系统语音。")
                .setNegativeButton("返回", null)
                .setPositiveButton("系统语音", (d, w) -> fallback.run())
                .show();
          });
    }
  }

  static String words(String response, String key) {
    return JsonParser.parseString(response)
        .getAsJsonObject()
        .get(key)
        .getAsString()
        .trim()
        .replaceAll("(?<=[\\p{IsHan}])\\s+(?=[\\p{IsHan}])", "");
  }

  static synchronized String prepare(Context app) throws IOException {
    File dir = new File(app.getNoBackupFilesDir(), ASSET);
    File marker = new File(dir, ".ready");
    if (!marker.isFile()) {
      copy(app, ASSET, dir);
      if (!marker.createNewFile()) throw new IOException("无法初始化语音模型");
    }
    return dir.getAbsolutePath();
  }

  private static void copy(Context app, String asset, File output) throws IOException {
    String[] children = app.getAssets().list(asset);
    if (children == null) throw new IOException("语音资源不可用");
    if (children.length > 0) {
      if (!output.isDirectory() && !output.mkdirs()) throw new IOException("没有存储空间");
      for (String child : children) copy(app, asset + "/" + child, new File(output, child));
    } else {
      File parent = output.getParentFile();
      if (parent == null || !parent.isDirectory() && !parent.mkdirs())
        throw new IOException("无法创建语音目录");
      try (InputStream in = app.getAssets().open(asset);
          OutputStream out = new FileOutputStream(output)) {
        byte[] bytes = new byte[32768];
        for (int n; (n = in.read(bytes)) != -1; ) out.write(bytes, 0, n);
      }
    }
  }
}
