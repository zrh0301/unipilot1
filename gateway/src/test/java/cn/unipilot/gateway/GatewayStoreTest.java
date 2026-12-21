package cn.unipilot.gateway;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class GatewayStoreTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  GatewayStore store;
  Path file;
  byte[] key = new byte[32];
  final long now = 1800000000L;

  @Before
  public void setup() throws Exception {
    Arrays.fill(key, (byte) 42);
    file = folder.getRoot().toPath().resolve("inbox.bin");
    store = new GatewayStore(file, key);
  }

  String challenge(String reply) {
    Matcher m = Pattern.compile("校验码 (\\d{6})").matcher(reply);
    assertTrue(m.find());
    return m.group(1);
  }

  GatewayStore.Pairing bind(String owner) throws Exception {
    GatewayStore.Pairing p = store.begin(now);
    String reply = store.onText(owner, UUID.randomUUID().toString(), "", "绑定 " + p.code, now);
    store.confirm(p.deviceToken, challenge(reply), now);
    return p;
  }

  @Test
  public void requiresBothQqAndDeviceConfirmation() throws Exception {
    GatewayStore.Pairing p = store.begin(now);
    assertEquals("WAITING_QQ", store.status(p.deviceToken, now).status);
    String code = challenge(store.onText("owner", "bind", "", "绑定 " + p.code, now));
    assertEquals("WAITING_DEVICE", store.status(p.deviceToken, now).status);
    assertThrows(SecurityException.class, () -> store.messages(p.deviceToken, now));
    store.confirm(p.deviceToken, code, now);
    assertEquals("BOUND", store.status(p.deviceToken, now).status);
  }

  @Test
  public void wrongCodesHaveDurableAttemptLimit() throws Exception {
    GatewayStore.Pairing p = store.begin(now);
    String correct = challenge(store.onText("owner", "bind", "", "绑定 " + p.code, now));
    for (int i = 0; i < 5; i++)
      assertThrows(SecurityException.class, () -> store.confirm(p.deviceToken, "bad", now));
    assertEquals("EXPIRED", store.status(p.deviceToken, now).status);
    GatewayStore reopened = new GatewayStore(file, key);
    assertThrows(SecurityException.class, () -> reopened.confirm(p.deviceToken, correct, now));
  }

  @Test
  public void deliveryDedupAndManualResendAreDifferent() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    store.onText("owner", "m1", "idx=1", "通知", now);
    assertNull(store.onText("owner", "m1", "idx=1", "通知", now));
    store.onText("owner", "m2", "idx=1", "通知", now);
    store.onText("owner", "m1", "idx=2", "另一分段", now);
    assertEquals(3, store.messages(p.deviceToken, now).size());
  }

  @Test
  public void ackDeletesTextButReplayDoesNotRestoreIt() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    store.onText("owner", "notice", "", "PRIVATE_SENTINEL", now);
    String id = store.messages(p.deviceToken, now).get(0).id;
    store.ack(p.deviceToken, id, now);
    store.ack(p.deviceToken, id, now);
    assertNull(store.onText("owner", "notice", "", "PRIVATE_SENTINEL", now));
    assertTrue(store.messages(p.deviceToken, now).isEmpty());
  }

  @Test
  public void messagesSurviveRestartEncryptedAtRest() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    store.onText("owner", "notice", "", "PRIVATE_SENTINEL", now);
    assertFalse(
        new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)
            .contains("PRIVATE_SENTINEL"));
    GatewayStore reopened = new GatewayStore(file, key);
    assertEquals("PRIVATE_SENTINEL", reopened.messages(p.deviceToken, now).get(0).text);
    byte[] wrong = key.clone();
    wrong[0] ^= 1;
    assertThrows(Exception.class, () -> new GatewayStore(file, wrong));
  }

  @Test
  public void oneUserCannotReadOrAckAnotherUsersInbox() throws Exception {
    GatewayStore.Pairing a = bind("a"), b = bind("b");
    store.onText("a", "msg", "", "private A", now);
    String id = store.messages(a.deviceToken, now).get(0).id;
    store.ack(b.deviceToken, id, now);
    assertTrue(store.messages(b.deviceToken, now).isEmpty());
    assertEquals(1, store.messages(a.deviceToken, now).size());
    assertThrows(SecurityException.class, () -> store.messages("0".repeat(64), now));
  }

  @Test
  public void unbindStopsOldDeliveryAndDoesNotTransferMessages() throws Exception {
    GatewayStore.Pairing a = bind("a");
    store.onText("a", "msg", "", "old", now);
    store.unbind(a.deviceToken, now);
    GatewayStore.Pairing b = bind("a");
    assertTrue(store.messages(b.deviceToken, now).isEmpty());
    assertThrows(SecurityException.class, () -> store.messages(a.deviceToken, now));
  }

  @Test
  public void unboundTextIsNotSavedForLaterClaiming() throws Exception {
    store.onText("a", "before", "", "private unbound", now);
    GatewayStore.Pairing a = bind("a");
    assertTrue(store.messages(a.deviceToken, now).isEmpty());
  }

  @Test
  public void expiresUnclaimedTextAfterTwentyFourHours() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    store.onText("owner", "m", "", "text", now);
    assertEquals(1, store.messages(p.deviceToken, now + 86399).size());
    assertTrue(store.messages(p.deviceToken, now + 86400).isEmpty());
  }

  @Test
  public void expiredPairingCannotBeConfirmed() throws Exception {
    GatewayStore.Pairing p = store.begin(now);
    String code = challenge(store.onText("owner", "bind", "", "绑定 " + p.code, now));
    assertThrows(SecurityException.class, () -> store.confirm(p.deviceToken, code, now + 300));
  }

  @Test
  public void blocksSilentRebindingOfConfirmedOwner() throws Exception {
    GatewayStore.Pairing first = bind("owner"), second = store.begin(now);
    String result = store.onText("owner", "bindagain", "", "绑定 " + second.code, now);
    assertTrue(result.contains("先从原手机解绑"));
    assertEquals("WAITING_QQ", store.status(second.deviceToken, now).status);
    assertEquals("BOUND", store.status(first.deviceToken, now).status);
  }

  @Test
  public void qqOwnerCanRevokeLostDeviceBinding() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    store.onText("owner", "m", "", "old private", now);
    assertTrue(store.onText("owner", "revoke", "", "/unipilot 解绑", now).contains("已解除"));
    assertThrows(SecurityException.class, () -> store.messages(p.deviceToken, now));
    GatewayStore.Pairing next = bind("owner");
    assertTrue(store.messages(next.deviceToken, now).isEmpty());
  }

  @Test
  public void dedupMetadataOutlivesUnclaimedText() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    store.onText("owner", "m", "", "old private", now);
    assertTrue(store.messages(p.deviceToken, now + 86400).isEmpty());
    assertNull(store.onText("owner", "m", "", "old private", now + 86400));
  }

  @Test
  public void deliversAtMostTenMessagesPerPull() throws Exception {
    GatewayStore.Pairing p = bind("owner");
    for (int i = 0; i < 12; i++) store.onText("owner", "m" + i, "", "text" + i, now);
    java.util.List<GatewayStore.PublicMessage> first = store.messages(p.deviceToken, now);
    assertEquals(10, first.size());
    for (GatewayStore.PublicMessage m : first) store.ack(p.deviceToken, m.id, now);
    assertEquals(2, store.messages(p.deviceToken, now).size());
  }

  @Test
  public void longRecordPagesRemainReadableOnAndroid() throws Exception {
    GatewayStore.Pairing pairing = bind("owner");
    for (int i = 0; i < 8; i++) store.onText("owner", "long-" + i, "", "<".repeat(12000), now);
    int count = 0;
    while (true) {
      var page = store.messages(pairing.deviceToken, now);
      if (page.isEmpty()) break;
      assertTrue(
          new com.google.gson.Gson()
                  .toJson(page)
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                  .length
              < 262144);
      for (var item : page) {
        store.ack(pairing.deviceToken, item.id, now);
        count++;
      }
    }
    assertEquals(8, count);
  }
}
