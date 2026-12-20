package cn.unipilot.app;

import android.app.AlertDialog;
import android.os.*;
import android.speech.tts.*;
import android.view.WindowManager;
import cn.unipilot.core.PrivacyFilter;
import java.util.*;

/** Foreground, user-triggered playback. No network voices or automatic fallback. */
final class VoiceReader {
  private final MainActivity activity;
  private final Handler main = new Handler(Looper.getMainLooper());
  private AlertDialog dialog;
  private TextToSpeech engine;
  private int session;

  VoiceReader(MainActivity activity) {
    this.activity = activity;
  }

  static Voice offline(Set<Voice> voices) {
    if (voices == null) return null;
    Voice best = null;
    for (Voice v : voices) {
      if (v == null
          || v.isNetworkConnectionRequired()
          || !v.getLocale().getLanguage().equals("zh")
          || v.getFeatures() != null
              && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
      if (best == null || "CN".equals(v.getLocale().getCountry())) best = v;
    }
    return best;
  }

  static String clean(String text, String terms) {
    String result = PrivateTerms.hide(PrivacyFilter.mask(text), terms);
    return result.replaceAll("【[^】]{1,24}】", "隐私内容");
  }

  void preview(String text, Runnable dictate) {
    stop();
    int token = session;
    UniPilotApp.IO.execute(
        () -> {
          try {
            String safe = clean(text, new Settings(activity).get(PrivateTerms.KEY));
            main.post(
                () -> {
                  if (token != session || activity.isFinishing() || activity.isDestroyed()) return;
                  if (safe.length() > TextToSpeech.getMaxSpeechInputLength()) {
                    activity.toast("回复太长，请先选取较短的内容。");
                    return;
                  }
                  AlertDialog popup =
                      new AlertDialog.Builder(activity)
                          .setTitle("朗读回复")
                          .setMessage("只使用系统标记为离线的中文声音。请确认周围环境适合播放。\n\n" + safe)
                          .setPositiveButton("开始朗读", null)
                          .setNeutralButton(
                              "继续说",
                              (d, w) -> {
                                stop();
                                dictate.run();
                              })
                          .setNegativeButton("关闭", null)
                          .create();
                  dialog = popup;
                  popup.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                  popup.setOnDismissListener(
                      d -> {
                        if (dialog == popup) stop();
                      });
                  popup.show();
                  popup
                      .getButton(AlertDialog.BUTTON_POSITIVE)
                      .setOnClickListener(
                          v -> {
                            if (engine != null) {
                              stop();
                              return;
                            }
                            popup.getButton(AlertDialog.BUTTON_POSITIVE).setText("停止朗读");
                            try {
                              engine =
                                  new TextToSpeech(
                                      activity.getApplicationContext(),
                                      status -> main.post(() -> speak(token, status, safe)));
                            } catch (RuntimeException unavailable) {
                              failed(token);
                            }
                          });
                });
          } catch (Exception ex) {
            main.post(
                () -> {
                  if (token == session) activity.toast("未能完成隐私检查，已取消朗读。");
                });
          }
        });
  }

  private void speak(int token, int status, String safe) {
    if (token != session || engine == null) return;
    try {
      Voice voice = status == TextToSpeech.SUCCESS ? offline(engine.getVoices()) : null;
      if (voice == null
          || engine.setVoice(voice) != TextToSpeech.SUCCESS
          || engine.getVoice() == null
          || engine.getVoice().isNetworkConnectionRequired()
          || !voice.getName().equals(engine.getVoice().getName())) {
        failed(token);
        return;
      }
      engine.setOnUtteranceProgressListener(
          new UtteranceProgressListener() {
            public void onStart(String id) {}

            public void onDone(String id) {
              main.post(
                  () -> {
                    if (token != session || dialog == null) return;
                    release();
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText("再听一次");
                  });
            }

            public void onError(String id) {
              main.post(() -> failed(token));
            }
          });
      if (engine.speak(safe, TextToSpeech.QUEUE_FLUSH, null, "reply-" + token)
          == TextToSpeech.ERROR) failed(token);
    } catch (RuntimeException ex) {
      failed(token);
    }
  }

  private void failed(int token) {
    if (session != token) return;
    stop();
    activity.toast("离线中文朗读不可用，请在系统语音设置中检查离线语音包。");
  }

  private void release() {
    if (engine != null) {
      engine.stop();
      engine.shutdown();
      engine = null;
    }
  }

  void stop() {
    session++;
    release();
    AlertDialog old = dialog;
    dialog = null;
    if (old != null) old.dismiss();
  }
}
