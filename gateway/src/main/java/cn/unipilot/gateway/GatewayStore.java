package cn.unipilot.gateway;

import com.google.gson.Gson;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.function.Function;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Encrypted durable inbox. Every successful write is atomic before a webhook is acknowledged. */
public final class GatewayStore {
  private static final long TTL = 86400;
  private final Path file;
  private final SecretKeySpec key;
  private final SecureRandom random = new SecureRandom();
  private final Gson gson = new Gson();
  private Data state;

  static final class Link {
    String tokenHash, code, challenge, owner;
    long expires, created;
    boolean confirmed;
    int failedConfirmations;
  }

  static final class Message {
    String id, owner, text;
    long received;

    Message(String owner, String text, long at) {
      id = UUID.randomUUID().toString();
      this.owner = owner;
      this.text = text;
      received = at;
    }
  }

  static final class Data {
    List<Link> links = new ArrayList<>();
    List<Message> messages = new ArrayList<>();
    Map<String, Long> seen = new HashMap<>();
  }

  public static final class Pairing {
    public final String deviceToken, code;
    public final long expires;

    Pairing(String token, String code, long expires) {
      deviceToken = token;
      this.code = code;
      this.expires = expires;
    }
  }

  public static final class PairStatus {
    public final String status, code;

    PairStatus(String status, String code) {
      this.status = status;
      this.code = code;
    }
  }

  public static final class PublicMessage {
    public final String id, text;
    public final long received;

    PublicMessage(Message m) {
      id = m.id;
      text = m.text;
      received = m.received;
    }
  }

  public GatewayStore(Path file, byte[] storageKey) throws Exception {
    if (storageKey.length != 32) throw new IllegalArgumentException("Storage key must be 32 bytes");
    this.file = file.toAbsolutePath();
    key = new SecretKeySpec(storageKey.clone(), "AES");
    Files.createDirectories(this.file.getParent());
    if (Files.exists(this.file)) {
      byte[] bytes = Files.readAllBytes(this.file);
      if (bytes.length < 29 || bytes.length > 8 * 1024 * 1024 || bytes[0] != 1)
        throw new GeneralSecurityException("Invalid gateway storage");
      ByteBuffer b = ByteBuffer.wrap(bytes);
      b.get();
      byte[] iv = new byte[12];
      b.get(iv);
      byte[] ciphertext = new byte[b.remaining()];
      b.get(ciphertext);
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
      c.updateAAD("unipilot-gateway-v1".getBytes(StandardCharsets.UTF_8));
      state = gson.fromJson(new String(c.doFinal(ciphertext), StandardCharsets.UTF_8), Data.class);
      if (state == null) throw new GeneralSecurityException("Invalid gateway storage");
    } else state = new Data();
  }

  private String token(int bytes) {
    byte[] b = new byte[bytes];
    random.nextBytes(b);
    return HexFormat.of().formatHex(b);
  }

  private static String hash(String raw) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private void persist(Data next) throws Exception {
    byte[] raw = gson.toJson(next).getBytes(StandardCharsets.UTF_8);
    if (raw.length > 6 * 1024 * 1024) throw new IllegalStateException("Inbox capacity exceeded");
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, key);
    c.updateAAD("unipilot-gateway-v1".getBytes(StandardCharsets.UTF_8));
    byte[] encrypted = c.doFinal(raw),
        output =
            ByteBuffer.allocate(13 + encrypted.length)
                .put((byte) 1)
                .put(c.getIV())
                .put(encrypted)
                .array();
    Path temp = Files.createTempFile(file.getParent(), ".inbox-", ".tmp");
    try {
      Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
      try (java.nio.channels.FileChannel channel =
          java.nio.channels.FileChannel.open(temp, StandardOpenOption.WRITE)) {
        ByteBuffer data = ByteBuffer.wrap(output);
        while (data.hasRemaining()) channel.write(data);
        channel.force(true);
      }
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      try (java.nio.channels.FileChannel directory =
          java.nio.channels.FileChannel.open(file.getParent(), StandardOpenOption.READ)) {
        directory.force(true);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static void purge(Data data, long now) {
    data.messages.removeIf(m -> now - m.received >= TTL);
    data.seen.entrySet().removeIf(e -> now - e.getValue() >= 7 * TTL);
    data.links.removeIf(l -> !l.confirmed && now - l.created >= TTL);
  }

  private synchronized <T> T edit(long now, Function<Data, T> action) throws Exception {
    Data next = gson.fromJson(gson.toJson(state), Data.class);
    purge(next, now);
    T result = action.apply(next);
    persist(next);
    state = next;
    return result;
  }

  private static Link auth(Data data, String token) {
    if (token == null || token.length() != 64) throw new SecurityException("Unauthorized");
    String digest = hash(token);
    for (Link l : data.links)
      if (MessageDigest.isEqual(
          l.tokenHash.getBytes(StandardCharsets.US_ASCII),
          digest.getBytes(StandardCharsets.US_ASCII))) return l;
    throw new SecurityException("Unauthorized");
  }

  private static Link bound(Data data, String token) {
    Link l = auth(data, token);
    if (!l.confirmed) throw new SecurityException("Binding not confirmed");
    return l;
  }

  public Pairing begin(long now) throws Exception {
    return edit(
        now,
        d -> {
          if (d.links.size() >= 1000) throw new IllegalStateException("Pairing capacity exceeded");
          Link l = new Link();
          String raw = token(32);
          l.tokenHash = hash(raw);
          l.code = token(8).toUpperCase(Locale.ROOT);
          l.created = now;
          l.expires = now + 300;
          d.links.add(l);
          return new Pairing(raw, l.code, l.expires);
        });
  }

  public PairStatus status(String token, long now) throws Exception {
    return edit(
        now,
        d -> {
          Link l = auth(d, token);
          return new PairStatus(
              l.confirmed
                  ? "BOUND"
                  : now >= l.expires
                      ? "EXPIRED"
                      : l.owner == null ? "WAITING_QQ" : "WAITING_DEVICE",
              l.confirmed ? "" : l.code);
        });
  }

  public void confirm(String token, String challenge, long now) throws Exception {
    // Failed attempts must be persisted as well.
    boolean ok =
        edit(
            now,
            d -> {
              Link l = auth(d, token);
              if (l.confirmed) return true;
              if (now >= l.expires || l.owner == null || l.failedConfirmations >= 5) return false;
              if (challenge == null
                  || !MessageDigest.isEqual(
                      l.challenge.getBytes(StandardCharsets.US_ASCII),
                      challenge.getBytes(StandardCharsets.US_ASCII))) {
                l.failedConfirmations++;
                if (l.failedConfirmations >= 5) l.expires = now;
                return false;
              }
              if (d.links.stream()
                  .anyMatch(other -> other != l && other.confirmed && l.owner.equals(other.owner)))
                return false;
              l.confirmed = true;
              l.code = "";
              l.challenge = "";
              return true;
            });
    if (!ok) throw new SecurityException("Binding challenge invalid or expired");
  }

  public String onText(String owner, String messageId, String index, String text, long now)
      throws Exception {
    if (owner == null
        || !owner.matches("[A-Za-z0-9_-]{1,128}")
        || messageId == null
        || messageId.length() > 256
        || messageId.isEmpty()) throw new IllegalArgumentException("Invalid QQ identifiers");
    String dedup = hash(owner + "\u0000" + messageId + "\u0000" + index);
    return edit(
        now,
        d -> {
          if (d.seen.containsKey(dedup)) return null;
          if (d.seen.size() >= 20000) throw new IllegalStateException("Delivery capacity exceeded");
          d.seen.put(dedup, now);
          String body = text == null ? "" : text.trim();
          if (body.equals("/unipilot 解绑")) {
            d.messages.removeIf(m -> owner.equals(m.owner));
            d.links.removeIf(l -> owner.equals(l.owner));
            return "已解除此 QQ 的绑定并删除未领取文字。手机已保存的内容仍需在本机删除。";
          }
          java.util.regex.Matcher pairing =
              java.util.regex.Pattern.compile("^绑定\\s+([A-Fa-f0-9]{16})$").matcher(body);
          if (pairing.matches()) {
            String code = pairing.group(1).toUpperCase(Locale.ROOT);
            for (Link l : d.links)
              if (!l.confirmed && now < l.expires && l.code.equals(code)) {
                if (l.owner != null && !l.owner.equals(owner)) return "此绑定请求已被使用，请在本人手机重新发起。";
                if (d.links.stream()
                    .anyMatch(other -> other.confirmed && owner.equals(other.owner)))
                  return "此 QQ 已绑定，请先从原手机解绑。";
                l.owner = owner;
                if (l.challenge == null)
                  l.challenge = String.format(Locale.ROOT, "%06d", random.nextInt(1000000));
                return "请回到发起绑定的手机，输入校验码 " + l.challenge + "。请勿转发此码。";
              }
            return "绑定码无效或已过期，请在本人手机重新发起。";
          }
          Link target = null;
          for (Link l : d.links) if (l.confirmed && owner.equals(l.owner)) target = l;
          if (target == null) return "请先在 UniPilot 发起绑定。未绑定的文字不会保存。";
          if (body.isEmpty() || body.length() > 12000)
            return "没有收到完整文字。请单独转发通知正文，或复制必要文字发来（最多 12000 字）。";
          long count = d.messages.stream().filter(m -> owner.equals(m.owner)).count();
          if (count >= 100) return "未领取消息已满，请先打开 UniPilot 领取后重新发送。";
          d.messages.add(new Message(owner, body, now));
          return "已收件。已开启自动安排的手机将在同步后处理，结果请看 UniPilot 的 QQ 收件。";
        });
  }

  public List<PublicMessage> messages(String token, long now) throws Exception {
    return edit(
        now,
        d -> {
          Link l = bound(d, token);
          List<PublicMessage> out = new ArrayList<>();
          // Stay below the Android response limit even for long, escaped chat records.
          int bytes = 0;
          for (Message m : d.messages) {
            if (!l.owner.equals(m.owner)) continue;
            PublicMessage next = new PublicMessage(m);
            bytes += gson.toJson(next).getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 250000 || out.size() >= 10) break;
            out.add(next);
          }
          return out;
        });
  }

  public void ack(String token, String id, long now) throws Exception {
    edit(
        now,
        d -> {
          Link l = bound(d, token);
          d.messages.removeIf(m -> m.owner.equals(l.owner) && m.id.equals(id));
          return null;
        });
  }

  public void unbind(String token, long now) throws Exception {
    edit(
        now,
        d -> {
          Link l = auth(d, token);
          if (l.owner != null) d.messages.removeIf(m -> m.owner.equals(l.owner));
          d.links.remove(l);
          return null;
        });
  }

  public void cleanup(long now) throws Exception {
    edit(now, d -> null);
  }
}
