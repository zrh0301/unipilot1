package cn.unipilot.app;

import android.security.keystore.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Platform AES-GCM. A failed decryption is reported and never silently replaces user data. */
public final class Vault {
  private static final String ALIAS = "cn.unipilot.local.v1";

  private static synchronized SecretKey key() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
    KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    gen.init(
        new KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
    return gen.generateKey();
  }

  public synchronized byte[] seal(String plain, String purpose) throws Exception {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, key());
    c.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
    byte[] data = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
    return ByteBuffer.allocate(1 + 12 + data.length).put((byte) 1).put(c.getIV()).put(data).array();
  }

  public synchronized String open(byte[] data, String purpose) throws Exception {
    if (data.length < 29 || data[0] != 1) throw new GeneralSecurityException("本地数据格式损坏");
    ByteBuffer b = ByteBuffer.wrap(data);
    b.get();
    byte[] iv = new byte[12];
    b.get(iv);
    byte[] payload = new byte[b.remaining()];
    b.get(payload);
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
    c.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
    return new String(c.doFinal(payload), StandardCharsets.UTF_8);
  }
}
