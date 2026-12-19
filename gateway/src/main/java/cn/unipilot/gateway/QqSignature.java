package cn.unipilot.gateway;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.NamedParameterSpec;
import java.util.*;

/** QQ Webhook Ed25519 as specified by QQ. No custom signature algorithm. */
public final class QqSignature {
  private final KeyPair keys;

  public QqSignature(String secret) throws GeneralSecurityException {
    byte[] input = secret.getBytes(StandardCharsets.UTF_8);
    if (input.length == 0) throw new IllegalArgumentException("QQ_BOT_SECRET is required");
    byte[] seed = new byte[32];
    for (int i = 0; i < seed.length; i++) seed[i] = input[i % input.length];
    KeyPairGenerator gen = KeyPairGenerator.getInstance("Ed25519");
    gen.initialize(new NamedParameterSpec("Ed25519"), new SeedRandom(seed));
    keys = gen.generateKeyPair();
  }

  private static final class SeedRandom extends SecureRandom {
    private final byte[] seed;
    private int offset;

    SeedRandom(byte[] seed) {
      this.seed = seed.clone();
    }

    @Override
    public void nextBytes(byte[] target) {
      if (offset + target.length > seed.length)
        throw new IllegalStateException("Unexpected Ed25519 provider entropy request");
      System.arraycopy(seed, offset, target, 0, target.length);
      offset += target.length;
    }
  }

  public String sign(String timestamp, String token) throws GeneralSecurityException {
    Signature signer = Signature.getInstance("Ed25519");
    signer.initSign(keys.getPrivate());
    signer.update((timestamp + token).getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(signer.sign());
  }

  public boolean verify(String timestamp, byte[] body, String hex, long nowSeconds) {
    try {
      if (timestamp == null
          || hex == null
          || Math.abs(Math.subtractExact(Long.parseLong(timestamp), nowSeconds)) > 300)
        return false;
      byte[] signature = HexFormat.of().parseHex(hex);
      if (signature.length != 64) return false;
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(keys.getPublic());
      verifier.update(timestamp.getBytes(StandardCharsets.UTF_8));
      verifier.update(body);
      return verifier.verify(signature);
    } catch (Exception e) {
      return false;
    }
  }
}
