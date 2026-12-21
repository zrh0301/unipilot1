package cn.unipilot.app;

import android.content.*;
import android.util.Base64;

public final class Settings {
  private final android.content.SharedPreferences prefs;
  private final Vault vault = new Vault();
  private final Context context;

  public Settings(Context c) {
    context = c.getApplicationContext();
    prefs = c.getSharedPreferences("private_settings", Context.MODE_PRIVATE);
  }

  public String get(String name) throws Exception {
    String s = prefs.getString(name, "");
    return s.isEmpty() ? "" : vault.open(Base64.decode(s, Base64.NO_WRAP), "setting:" + name);
  }

  public void set(String name, String value) throws Exception {
    if (!prefs
        .edit()
        .putString(
            name,
            value.isEmpty()
                ? ""
                : Base64.encodeToString(vault.seal(value, "setting:" + name), Base64.NO_WRAP))
        .commit()) throw new IllegalStateException("设置保存失败");
  }

  public static final class ModelConfig {
    public final String endpoint, model, key;

    public ModelConfig(String endpoint, String model, String key) {
      this.endpoint = endpoint;
      this.model = model;
      this.key = key;
    }
  }

  cn.unipilot.core.SecretaryProfile secretaryProfile() throws Exception {
    String raw = get(SecretaryController.PROFILE);
    return raw.isEmpty()
        ? new cn.unipilot.core.SecretaryProfile()
        : new com.google.gson.Gson().fromJson(raw, cn.unipilot.core.SecretaryProfile.class);
  }

  public ModelConfig model() throws Exception {
    if (BuildConfig.DEMO && !prefs.contains("modelConfig")) {
      try (java.io.InputStream in = context.getAssets().open("demo-provider.json");
          java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream()) {
        byte[] buffer = new byte[1024];
        int n;
        while ((n = in.read(buffer)) != -1) {
          bytes.write(buffer, 0, n);
          if (bytes.size() > 8192) throw new IllegalStateException("演示模型配置过大");
        }
        ModelConfig config =
            new com.google.gson.Gson().fromJson(bytes.toString("UTF-8"), ModelConfig.class);
        if (config == null
            || config.endpoint == null
            || config.model == null
            || config.key == null
            || config.key.isEmpty()) throw new IllegalStateException("演示模型配置无效");
        StudyCloud.endpoint(config.endpoint);
        return config;
      }
    }
    String raw = get("modelConfig");
    return raw.isEmpty()
        ? new ModelConfig("", "", "")
        : new com.google.gson.Gson().fromJson(raw, ModelConfig.class);
  }

  public void model(ModelConfig config) throws Exception {
    set("modelConfig", new com.google.gson.Gson().toJson(config));
  }
}
