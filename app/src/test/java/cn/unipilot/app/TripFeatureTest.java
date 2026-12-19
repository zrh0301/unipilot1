package cn.unipilot.app;

import static cn.unipilot.app.SecretaryChatTest.*;
import static org.junit.Assert.*;
import static org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog;

import android.app.*;
import android.content.*;
import android.view.View;
import android.widget.*;
import cn.unipilot.core.*;
import cn.unipilot.core.Model.State;
import cn.unipilot.gateway.TripServer;
import java.nio.file.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = AndroidFlowTest.EphemeralKey.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class TripFeatureTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private final Context app = RuntimeEnvironment.getApplication();
  private final Settings settings = new Settings(app);

  private TripPlan outing() {
    TripPlan p = new TripPlan();
    p.date = Time.today().plusDays(2).toString();
    p.first = 840;
    p.last = 870;
    p.duration = 90;
    p.places = new String[] {"科技馆", "美术馆"};
    p.costs = new int[] {70, 60};
    return p;
  }

  private TripPlan.Profile answers() {
    TripPlan.Profile q = new TripPlan.Profile();
    q.earliest = 780;
    q.latest = 1020;
    q.budget = 80;
    q.travel = new int[] {30, 20};
    q.rating = new int[] {2, 1};
    return q;
  }

  private Settings other(int i) {
    return new Settings(
        new ContextWrapper(app) {
          @Override
          public SharedPreferences getSharedPreferences(String n, int mode) {
            return app.getSharedPreferences("phone-" + i + "-" + n, mode);
          }
        });
  }

  @Test
  @Config(shadows = {AndroidFlowTest.EphemeralKey.class, ModelTransport.class})
  public void tripAssistantOnlyGetsMaskedPersonalTextAndVenueNumbers() throws Exception {
    ModelTransport.replies.clear();
    ModelTransport.requests.clear();
    ModelTransport.replies.add("{\"latest\":\"17:00\",\"rating1\":2}");
    var config =
        new Settings.ModelConfig("https://model.example/v1", "test-model", "synthetic-key");
    TripPlan p = outing();
    var result = TripAdvisor.suggest(config, p, "我叫张三，电话13800001234，住在幸福小区3栋。首选科技馆，17:00回家");
    assertEquals("17:00", result.get("latest").getAsString());
    assertEquals(2, result.get("rating1").getAsInt());
    String outgoing = ModelTransport.requests.get(0).toString();
    for (String secret : new String[] {"张三", "13800001234", "幸福小区", "科技馆", "美术馆", p.date})
      assertFalse(secret, outgoing.contains(secret));
    assertTrue(outgoing.contains("首选地点1"));
    assertTrue(outgoing.contains("17:00"));
  }

  @Test
  public void privateVenueRejectedBeforeCreatingMembershipOrConnecting() throws Exception {
    var local = other(8);
    local.set(PrivateTerms.KEY, "科技馆");
    var client = TripClient.setup(local, "https://trip.invalid", null);
    assertThrows(IllegalArgumentException.class, () -> client.createOrRevise(outing(), 2, null));
    assertNull(TripClient.restore(local));
  }

  @Test
  public void fourClientsNegotiateAndSaveOnceOverLoopback() throws Exception {
    Path dir = folder.getRoot().toPath();
    try (TripServer server = new TripServer(dir, 0)) {
      server.start();
      background(
          () -> {
            String root = "http://127.0.0.1:" + server.port();
            TripClient[] phones = new TripClient[4];
            TripClient host = phones[0] = TripClient.setup(settings, root, null);
            TripPlan p = outing();
            var initial = host.createOrRevise(p, 4, null);
            assertEquals(1, initial.joined);
            String code = host.code();
            assertFalse(settings.get("trip-session-v1").isEmpty());
            assertFalse(
                app.getSharedPreferences("private_settings", 0)
                    .getString("trip-session-v1", "")
                    .contains(code.substring(4)));
            for (int i = 1; i < 4; i++) {
              phones[i] = TripClient.setup(other(i), root, code);
              assertEquals(i + 1, phones[i].join().joined);
            }
            TripClient outsider = TripClient.setup(other(5), root, code);
            assertEquals(403, assertThrows(Network.HttpFailure.class, outsider::read).status);
            assertEquals(409, assertThrows(Network.HttpFailure.class, outsider::join).status);
            var state = new State();
            var forms = new TripClient.Room[4];
            for (int i = 0; i < 4; i++) forms[i] = phones[i].read();
            for (int i = 0; i < 4; i++) {
              var room = forms[i];
              assertEquals(0, room.ranked.length);
              TripPlan.Profile profile = answers();
              if (i == 3) profile.budget = 50;
              phones[i].vote(room, profile, p.evaluate(profile, state, Time.now()), state);
            }
            assertEquals(0, host.read().ranked.length);
            var guest = phones[3];
            var choice = answers();
            choice.budget = 60;
            guest.vote(guest.read(), choice, p.evaluate(choice, state, Time.now()), state);
            var current = host.read();
            assertArrayEquals(new int[] {1, 3}, current.ranked);
            assertEquals(1, host.agree(current, 1, state).agreements);
            assertEquals(1, host.agree(current, 1, state).agreements);
            assertEquals(
                409,
                assertThrows(Network.HttpFailure.class, () -> phones[1].agree(current, 3, state))
                    .status);
            var revoked = host.withdraw(current);
            assertEquals(0, revoked.agreements);
            assertEquals(
                409,
                assertThrows(Network.HttpFailure.class, () -> host.agree(current, 1, state))
                    .status);
            for (var phone : phones) phone.agree(phone.read(), 1, state);
            var restored = TripClient.restore(settings);
            assertEquals(code, restored.code());
            var finished = restored.read();
            assertTrue(finished.done());
            assertEquals(
                409,
                assertThrows(
                        Network.HttpFailure.class, () -> restored.createOrRevise(p, 4, finished))
                    .status);
            Repository repo = Repository.get(app);
            repo.save(new State(), repo.load().revision, false);
            assertEquals(1, restored.save(finished, app).savedCount);
            assertEquals(1, restored.save(finished, app).savedCount);
            assertEquals(1, repo.load().events.size());
            assertEquals(1, repo.load().alarms.size());
            try (var list = Files.list(dir)) {
              String raw =
                  new String(
                      Files.readAllBytes(list.findFirst().get()),
                      java.nio.charset.StandardCharsets.UTF_8);
              assertFalse(raw.contains("美术馆"));
              assertFalse(raw.contains(p.date));
              assertFalse(raw.contains(code.substring(4)));
            }
            return null;
          });
    }
  }

  @Test
  public void revisedPlansAndServerRestartInvalidateOldAnswers() throws Exception {
    Path dir = folder.getRoot().toPath();
    int port;
    try (TripServer server = new TripServer(dir, 0)) {
      port = server.port();
      server.start();
      background(
          () -> {
            String root = "http://127.0.0.1:" + server.port();
            TripClient host = TripClient.setup(settings, root, null);
            TripPlan p = outing();
            var r = host.createOrRevise(p, 2, null);
            TripClient guest = TripClient.setup(other(2), root, host.code());
            guest.join();
            var state = new State();
            var mine = answers();
            r = host.vote(r, mine, p.evaluate(mine, state, Time.now()), state);
            var oldForm = guest.read();
            String oldVotes = p.evaluate(mine, state, Time.now());
            p.duration = 60;
            var updated = guest.createOrRevise(p, 2, r);
            assertEquals(
                409,
                assertThrows(
                        Network.HttpFailure.class, () -> guest.vote(oldForm, mine, oldVotes, state))
                    .status);
            assertEquals(0, updated.replies);
            assertNull(host.profile(updated));
            assertEquals(60, host.read().plan.duration);
            guest.leave(updated);
            assertEquals(1, host.read().joined);
            assertEquals(403, assertThrows(Network.HttpFailure.class, guest::read).status);
            return null;
          });
    }
    try (TripServer server = new TripServer(dir, port)) {
      server.start();
      assertEquals(60, (int) background(() -> TripClient.restore(settings).read().plan.duration));
    }
  }

  private static EditText input(View root, String label) {
    return all(root, EditText.class).stream()
        .filter(e -> label.contentEquals(e.getContentDescription()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  public void hostCreatesRoomAndAnswersQuestionsWithoutModel() throws Exception {
    try (TripServer server = new TripServer(folder.getRoot().toPath(), 0)) {
      server.start();
      settings.set("trip-session-v1", "");
      try (var ui = Robolectric.buildActivity(TripActivity.class).setup()) {
        View root = ui.get().findViewById(android.R.id.content);
        until("欢迎页", () -> button(root, "发起出行") != null);
        input(root, "服务地址（含 https://）").setText("http://127.0.0.1:" + server.port());
        button(root, "发起出行").performClick();
        input(root, "地点 1").setText("美术馆");
        input(root, "人均费用 1（元）").setText("60");
        button(root, "核对并创建").performClick();
        getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        until("创建成功", () -> button(root, "和我的助理商量") != null);
        button(root, "和我的助理商量").performClick();
        for (String label : new String[] {"13:00", "16:30", "80", "20"})
          button(root, label).performClick();
        all(root, Spinner.class).get(0).setSelection(3);
        button(root, "检查我的空闲时间").performClick();
        until("评价尚未发送", () -> getLatestAlertDialog().isShowing());
        assertEquals(0, background(() -> TripClient.restore(settings).read()).replies);
        getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        until("答复完成", () -> button(root, "修改我的答复") != null);
        assertEquals(1, background(() -> TripClient.restore(settings).read()).replies);
      }
    }
  }
}
