package cn.unipilot.app;

import android.app.*;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.text.InputType;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import cn.unipilot.core.PrivacyFilter;
import com.google.gson.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Final check on a private copy. Background, cancellation and timeout all fail closed. */
final class UploadReview {
  static final class Cancelled extends IOException {
    Cancelled() {
      super("已取消本次外发，没有发送给模型。");
    }
  }

  private static volatile WeakReference<Activity> current = new WeakReference<>(null);
  private static AlertDialog open;

  static final class Tracker implements Application.ActivityLifecycleCallbacks {
    @Override
    public void onActivityResumed(Activity a) {
      current = new WeakReference<>(a);
    }

    @Override
    public void onActivityPaused(Activity a) {
      if (current.get() == a) {
        current.clear();
        if (open != null) open.dismiss();
      }
    }

    @Override
    public void onActivityStarted(Activity a) {}

    @Override
    public void onActivityStopped(Activity a) {}

    @Override
    public void onActivityDestroyed(Activity a) {}

    @Override
    public void onActivityCreated(Activity a, Bundle b) {}

    @Override
    public void onActivitySaveInstanceState(Activity a, Bundle b) {}
  }

  // History can be replayed on every turn. Remember only fingerprints of reviewed, masked
  // segments in this process, scoped to the destination. New messages always get a fresh check.
  private static final Set<String> reviewed = Collections.synchronizedSet(new LinkedHashSet<>());
  private static final Pattern MASK = Pattern.compile("【(?:口令|链接|号码|账号|邮箱|证件|住址|姓名|隐藏)】");
  private final List<JsonObject> flagged = new ArrayList<>();
  private final Set<String> fingerprints = new HashSet<>();
  private boolean manual;
  private final JsonObject data;
  private final List<JsonObject> texts = new ArrayList<>();
  private JsonObject image;
  private Bitmap bitmap;
  private List<LocalOcr.Line> lines = Collections.emptyList();
  private final CountDownLatch finished = new CountDownLatch(1);
  private boolean accepted;
  private AlertDialog dialog;

  private UploadReview(JsonObject original) throws IOException {
    data = original.deepCopy();
    for (JsonElement m : data.getAsJsonArray("messages")) {
      JsonObject message = m.getAsJsonObject();
      JsonElement content = message.get("content");
      if (content.isJsonArray()) {
        for (JsonElement element : content.getAsJsonArray()) {
          JsonObject part = element.getAsJsonObject();
          String type = part.get("type").getAsString();
          if (type.equals("text")) add(part);
          else if (type.equals("image_url") && image == null) {
            image = part.getAsJsonObject("image_url");
            String url = image.get("url").getAsString();
            if (!url.startsWith("data:image/jpeg;base64,")) throw new Cancelled();
            byte[] jpg = Base64.decode(url.substring(url.indexOf(',') + 1), Base64.NO_WRAP);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inMutable = true;
            bitmap = BitmapFactory.decodeByteArray(jpg, 0, jpg.length, options);
            if (bitmap == null) throw new Cancelled();
            try (LocalOcr ocr = new LocalOcr()) {
              lines = ocr.recognize(bitmap);
            }
          } else throw new Cancelled();
        }
      } else add(message);
    }
    if (texts.isEmpty()) throw new Cancelled();
  }

  private static String key(JsonObject part) {
    return part.has("role") ? "content" : "text";
  }

  private void add(JsonObject part) throws Cancelled {
    String field = key(part);
    if (!part.get(field).isJsonPrimitive() || !part.getAsJsonPrimitive(field).isString())
      throw new Cancelled();
    part.addProperty(field, PrivacyFilter.mask(part.get(field).getAsString()));
    texts.add(part);
  }

  static JsonObject approve(String endpoint, JsonObject body) throws Exception {
    Activity host = current.get();
    if (host == null || Looper.myLooper() == Looper.getMainLooper()) throw new Cancelled();
    UploadReview review = new UploadReview(body);
    String terms = new Settings(host).get(PrivateTerms.KEY);
    review.findRisks(endpoint, terms);
    review.hide(terms);
    if (current.get() != host) throw new Cancelled();
    if (review.image == null && review.flagged.isEmpty()) return review.data;
    host.runOnUiThread(() -> review.show(host, URI.create(endpoint).getHost()));
    try {
      if (!review.finished.await(3, TimeUnit.MINUTES) || !review.accepted) throw new Cancelled();
    } finally {
      host.runOnUiThread(
          () -> {
            if (review.dialog != null) review.dialog.dismiss();
          });
    }
    if (review.image != null) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      if (!review.bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out) || out.size() > 4194304)
        throw new Cancelled();
      review.image.addProperty(
          "url",
          "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
    }
    if (!review.manual) {
      synchronized (reviewed) {
        if (reviewed.size() + review.fingerprints.size() > 120) reviewed.clear();
        reviewed.addAll(review.fingerprints);
      }
    }
    return review.data;
  }

  static void forgetHistory() {
    reviewed.clear();
  }

  private static String role(JsonObject part) {
    return part.has("role") ? part.get("role").getAsString() : "user";
  }

  private static String excerpt(JsonObject part) {
    String s = part.get(key(part)).getAsString();
    if (!role(part).equals("system")) return s;
    // Only the pending data is user-generated. Never display instructions or examples.
    int from = s.indexOf(SecretaryCloud.PENDING);
    if (from < 0) return "";
    from += SecretaryCloud.PENDING.length();
    int until = s.lastIndexOf(SecretaryCloud.SLOT);
    return until > from ? s.substring(from, until) : s.substring(from);
  }

  private void findRisks(String endpoint, String terms) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    for (int i = texts.size() - 1; i >= 0; i--) {
      JsonObject part = texts.get(i);
      String value = PrivateTerms.hide(excerpt(part), terms);
      if (!MASK.matcher(value).find()) continue;
      byte[] id =
          digest.digest(
              (endpoint + "\n" + data.get("model") + "\n" + role(part) + "\n" + value)
                  .getBytes(StandardCharsets.UTF_8));
      String key = Base64.encodeToString(id, Base64.NO_WRAP);
      if (i != texts.size() - 1 && reviewed.contains(key)) continue;
      flagged.add(part);
      fingerprints.add(key);
    }
  }

  private void hide(String terms) {
    if (bitmap != null) LocalOcr.cover(bitmap, lines, terms);
    for (JsonObject part : texts) {
      String field = key(part);
      part.addProperty(field, PrivateTerms.hide(part.get(field).getAsString(), terms));
    }
  }

  private String preview() {
    StringBuilder out = new StringBuilder();
    for (JsonObject part : flagged) {
      String value = excerpt(part);
      if (role(part).equals("system")) {
        out.append("待安排事项中的隐私信息已遮盖。\n");
        continue;
      }
      out.append(role(part).equals("assistant") ? "历史回复" : "消息或附件").append("\n");
      Matcher matches = MASK.matcher(value);
      int shown = 0;
      while (matches.find(shown)) {
        int begin = Math.max(shown, matches.start() - 36);
        shown = Math.min(value.length(), matches.end() + 36);
        if (begin > 0) out.append("…");
        out.append(value, begin, shown);
        if (shown < value.length()) out.append("…");
        out.append("\n");
      }
    }
    return out.toString();
  }

  private void show(Activity a, String host) {
    if (current.get() != a || a.isFinishing() || a.isDestroyed() || open != null) {
      finished.countDown();
      return;
    }
    int pad = (int) (a.getResources().getDisplayMetrics().density * 18);
    LinearLayout box = new LinearLayout(a);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(pad, 0, pad, 0);
    TextView note = new TextView(a);
    note.setText(a.getString(R.string.upload_review, host, data.get("model").getAsString()));
    box.addView(note);
    CheckBox checked = new CheckBox(a);
    Cover cover = bitmap == null ? null : new Cover(a, bitmap);
    if (cover != null) {
      TextView explanation = new TextView(a);
      explanation.setText(
          lines.isEmpty()
              ? "本机未识别到文字。请检查图片中的文字、人脸和二维码，拖动涂黑隐私。"
              : "已用本机 OCR 遮盖命中的敏感文字行。可能漏识，不识别人脸和二维码。请拖动补涂。");
      box.addView(explanation);
      checked.setText("已核对图片，同意发送图中可见内容");
      box.addView(cover, -1, pad * 14);
      box.addView(checked);
    }
    EditText extra = new EditText(a);
    extra.setFilters(
        new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(1000)});
    extra.setHint("补充隐藏的词，每行一个");
    extra.setSaveEnabled(false);
    extra.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    extra.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    extra.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    box.addView(extra);
    Button apply = new Button(a);
    apply.setText("遮盖此词在本次请求中的全部内容");
    box.addView(apply);
    TextView text = new TextView(a);
    text.setText(preview());
    text.setTextSize(14);
    box.addView(text);
    apply.setOnClickListener(
        v -> {
          manual = true;
          hide(extra.getText().toString());
          if (cover != null) {
            checked.setChecked(false);
            cover.invalidate();
          }
          extra.setText("");
          text.setText(preview());
        });
    ScrollView scroll = new ScrollView(a);
    scroll.addView(box);
    dialog =
        new AlertDialog.Builder(a)
            .setTitle("本机脱敏核对")
            .setView(scroll)
            .setNegativeButton("不发送", null)
            .setPositiveButton("确认发送", null)
            .setOnDismissListener(
                d -> {
                  if (open == dialog) open = null;
                  finished.countDown();
                })
            .create();
    dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    open = dialog;
    dialog.show();
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              if (!extra.getText().toString().trim().isEmpty()) {
                apply.performClick();
                Toast.makeText(a, "已更新，请核对后再确认", Toast.LENGTH_SHORT).show();
                return;
              }
              if (bitmap != null && !checked.isChecked()) {
                Toast.makeText(a, "请先核对并勾选图片", Toast.LENGTH_SHORT).show();
                return;
              }
              accepted = current.get() == a;
              dialog.dismiss();
            });
  }

  /** Draw opaque strokes into the decoded bitmap. Only the flattened copy can leave the phone. */
  private final class Cover extends View {
    private final Paint ink = new Paint();
    private final RectF area = new RectF();
    private final Canvas canvas;
    private float lastX, lastY;

    Cover(Context context, Bitmap input) {
      super(context);
      canvas = new Canvas(input);
      ink.setColor(Color.BLACK);
      ink.setStrokeCap(Paint.Cap.ROUND);
      setContentDescription("在图片上拖动涂黑敏感区域");
    }

    @Override
    protected void onDraw(Canvas c) {
      float scale =
          Math.min(
              (float) getWidth() / bitmap.getWidth(), (float) getHeight() / bitmap.getHeight());
      float w = bitmap.getWidth() * scale, h = bitmap.getHeight() * scale;
      area.set(
          (getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
      c.drawBitmap(bitmap, null, area, null);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      if (area.isEmpty()) return false;
      int action = e.getActionMasked();
      float k = bitmap.getWidth() / area.width();
      float x = (e.getX() - area.left) * k, y = (e.getY() - area.top) * k;
      if (action == MotionEvent.ACTION_DOWN) {
        getParent().requestDisallowInterceptTouchEvent(true);
        ink.setStrokeWidth(18 * getResources().getDisplayMetrics().density * k);
        canvas.drawPoint(x, y, ink);
      } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
        canvas.drawLine(lastX, lastY, x, y, ink);
        if (action == MotionEvent.ACTION_UP) performClick();
      }
      lastX = x;
      lastY = y;
      invalidate();
      return true;
    }

    @Override
    public boolean performClick() {
      super.performClick();
      return true;
    }
  }
}
