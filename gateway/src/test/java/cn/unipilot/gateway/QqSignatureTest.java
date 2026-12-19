package cn.unipilot.gateway;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class QqSignatureTest {
  @Test
  public void matchesOfficialQqWebhookChallengeVector() throws Exception {
    QqSignature s = new QqSignature("DG5g3B4j9X2KOErG");
    assertEquals(
        "87befc99c42c651b3aac0278e71ada338433ae26fcb24307bdc5ad38c1adc2d01bcfcadc0842edac85e85205028a1132afe09280305f13aa6909ffc2d652c706",
        s.sign("1725442341", "Arq0D5A61EgUu4OxUvOp"));
  }

  @Test
  public void rejectsTamperingAndExpiredTimestamp() throws Exception {
    QqSignature s = new QqSignature("test-secret");
    long now = 1800000000L;
    String ts = "" + now, body = "{\"op\":0}", sig = s.sign(ts, body);
    assertTrue(s.verify(ts, body.getBytes(StandardCharsets.UTF_8), sig, now));
    assertFalse(s.verify(ts, (body + " ").getBytes(StandardCharsets.UTF_8), sig, now));
    assertFalse(s.verify(ts, body.getBytes(StandardCharsets.UTF_8), sig, now + 301));
    assertFalse(s.verify(ts, body.getBytes(StandardCharsets.UTF_8), "invalid", now));
    assertFalse(s.verify("0", body.getBytes(StandardCharsets.UTF_8), sig, now));
  }

  @Test
  public void refusesEmptySecret() {
    assertThrows(IllegalArgumentException.class, () -> new QqSignature(""));
  }
}
