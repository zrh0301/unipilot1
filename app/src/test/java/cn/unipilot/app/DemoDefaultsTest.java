package cn.unipilot.app;

import static org.junit.Assert.*;

import android.content.Context;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = AndroidFlowTest.EphemeralKey.class)
public class DemoDefaultsTest {
  private Settings settings;

  @Before
  public void reset() {
    Context c = RuntimeEnvironment.getApplication();
    c.getSharedPreferences("private_settings", Context.MODE_PRIVATE).edit().clear().commit();
    settings = new Settings(c);
  }

  @Test
  public void freshInstallHasDefaultsOnlyInDemo() throws Exception {
    Settings.ModelConfig config = settings.model();
    if (BuildConfig.DEMO) {
      assertEquals(
          "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions",
          config.endpoint);
      assertFalse(config.model.isEmpty());
      assertTrue("演示凭据未打包", config.key.length() > 20);
    } else {
      assertTrue(config.endpoint.isEmpty());
      assertTrue(config.key.isEmpty());
    }
  }

  @Test
  public void savedConfigOverridesBundledAndClearDisablesIt() throws Exception {
    settings.model(
        new Settings.ModelConfig(
            "https://example.org/v1/chat/completions", "test-model", "test-key"));
    assertEquals("test-model", settings.model().model);
    settings.set("modelConfig", "");
    assertTrue(settings.model().key.isEmpty());
    assertTrue(settings.model().endpoint.isEmpty());
  }
}
