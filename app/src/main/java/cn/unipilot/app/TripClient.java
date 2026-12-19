package cn.unipilot.app;

import cn.unipilot.core.*;
import cn.unipilot.core.Model.State;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/**
 * One local membership. The invitation key and the private answers never enter the transport DTO.
 */
final class TripClient {
  private static final Gson JSON = new Gson();
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String PREF = "trip-session-v1";
  private final Settings store;
  private final Session session;

  private static final class Session {
    String host, invite, key, token;
    TripPlan.Profile profile;
    int profileVersion;
  }

  static final class Room {
    String box, mine;
    int ballot, size, total, joined, replies, agreements, savedCount, choice, version, planVersion;
    boolean owner, agreed, saved;
    long expires;
    int[] ranked;
    transient TripPlan plan;

    boolean done() {
      return agreements == total;
    }

    boolean changed(Room r) {
      return version != r.version
          || joined != r.joined
          || agreements != r.agreements
          || savedCount != r.savedCount
          || choice != r.choice;
    }
  }

  private TripClient(Settings store, Session session) {
    this.store = store;
    this.session = session;
  }

  static TripClient restore(Settings store) throws Exception {
    String raw = store.get(PREF);
    return raw.isEmpty() ? null : new TripClient(store, JSON.fromJson(raw, Session.class));
  }

  static TripClient setup(Settings store, String host, String code) {
    Session s = new Session();
    s.host = host.trim().replaceAll("/+$", "");
    Network.validate(s.host, true);
    if (code == null) {
      s.key = encode(random(32));
    } else {
      String value = code.trim();
      if (!value.matches("UP1[.][a-zA-Z0-9_-]{43}"))
        throw new IllegalArgumentException("请粘贴完整的 UP1 邀请口令");
      String[] parts = value.split("[.]");
      s.key = parts[1];
    }
    try {
      s.invite =
          encode(
              Arrays.copyOf(
                  MessageDigest.getInstance("SHA-256")
                      .digest(("join/" + s.key).getBytes(StandardCharsets.US_ASCII)),
                  16));
    } catch (NoSuchAlgorithmException ex) {
      throw new AssertionError(ex);
    }
    s.token = encode(random(32));
    return new TripClient(store, s);
  }

  private void persist() throws Exception {
    store.set(PREF, JSON.toJson(session));
  }

  void forget() throws Exception {
    store.set(PREF, "");
  }

  String code() {
    return "UP1." + session.key;
  }

  String host() {
    return session.host;
  }

  TripPlan.Profile profile(Room r) {
    return session.profileVersion == r.planVersion ? session.profile : null;
  }

  private static byte[] random(int size) {
    byte[] bytes = new byte[size];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  private static String encode(byte[] data) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  private Cipher cipher(int mode, byte[] iv, int version) throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        mode,
        new SecretKeySpec(Base64.getUrlDecoder().decode(session.key), "AES"),
        new GCMParameterSpec(128, iv));
    cipher.updateAAD(("UP1/" + session.invite + "/" + version).getBytes(StandardCharsets.US_ASCII));
    return cipher;
  }

  private String encrypt(TripPlan plan, int version) throws GeneralSecurityException {
    byte[] iv = random(12);
    byte[] bytes =
        cipher(Cipher.ENCRYPT_MODE, iv, version)
            .doFinal(JSON.toJson(plan).getBytes(StandardCharsets.UTF_8));
    byte[] boxed = Arrays.copyOf(iv, iv.length + bytes.length);
    System.arraycopy(bytes, 0, boxed, iv.length, bytes.length);
    return encode(boxed);
  }

  private Room request(String op, Room r, JsonObject data) throws Exception {
    data.addProperty("invite", session.invite);
    data.addProperty("op", op);
    if (r != null) data.addProperty("version", r.version);
    JsonObject resp = Network.request(session.host + "/v1/trips", "POST", session.token, data);
    if (op.equals("leave")) return null;
    Room next = JSON.fromJson(resp, Room.class);
    byte[] bytes = Base64.getUrlDecoder().decode(next.box);
    byte[] decrypted =
        cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(bytes, 12), next.planVersion)
            .doFinal(bytes, 12, bytes.length - 12);
    next.plan = JSON.fromJson(new String(decrypted, StandardCharsets.UTF_8), TripPlan.class);
    next.plan.validate();
    if (next.size != next.plan.size()
        || next.total < 2
        || next.total > 4
        || next.ranked == null
        || next.choice < -1
        || next.choice >= next.size
        || next.done() && next.choice < 0
        || next.mine != null && (next.mine.length() != next.size || !next.mine.matches("[012]+")))
      throw new GeneralSecurityException();
    for (int index : next.ranked) next.plan.place(index);
    return next;
  }

  Room createOrRevise(TripPlan plan, int total, Room previous) throws Exception {
    plan.validate();
    String terms = store.get(PrivateTerms.KEY);
    for (String name : plan.places)
      if (!PrivateTerms.hide(name, terms).equals(name))
        throw new IllegalArgumentException("地点包含本机隐私词，请使用公共场馆名");
    JsonObject body = new JsonObject();
    body.addProperty("total", total);
    body.addProperty("size", plan.size());
    body.addProperty("box", encrypt(plan, previous == null ? 1 : previous.planVersion + 1));
    if (previous == null) persist();
    return request(previous == null ? "create" : "revise", previous, body);
  }

  Room join() throws Exception {
    persist();
    return request("join", null, new JsonObject());
  }

  Room read() throws Exception {
    return request("read", null, new JsonObject());
  }

  Room withdraw(Room r) throws Exception {
    return request("withdraw", r, new JsonObject());
  }

  void leave(Room r) throws Exception {
    if (!r.done()) request("leave", r, new JsonObject());
    forget();
  }

  Room vote(Room r, TripPlan.Profile p, String reviewed, State state) throws Exception {
    if (!reviewed.equals(r.plan.evaluate(p, state, Time.now())))
      throw new IllegalStateException("日程已变化，请重新核对候选");
    JsonObject body = new JsonObject();
    body.addProperty("ballot", r.ballot);
    body.addProperty("votes", reviewed);
    Room result = request("vote", r, body);
    session.profile = p;
    session.profileVersion = r.planVersion;
    persist();
    return result;
  }

  Room agree(Room r, int option, State state) throws Exception {
    TripPlan.Profile p = profile(r);
    if (p == null
        || !r.plan.evaluate(p, state, Time.now()).equals(r.mine)
        || r.mine.charAt(option) == '0') throw new IllegalStateException("可行时间已变化，请重新提交偏好");
    JsonObject body = new JsonObject();
    body.addProperty("choice", option);
    return request("agree", r, body);
  }

  Room save(Room r, android.content.Context context) throws Exception {
    Room latest = read();
    if (!latest.done()
        || !latest.agreed
        || latest.version != r.version
        || latest.choice != r.choice
        || !latest.box.equals(r.box)
        || profile(r) == null) throw new IllegalStateException("请核对最新定案和个人条件");
    String id =
        "trip-"
            + encode(
                MessageDigest.getInstance("SHA-256")
                    .digest(session.invite.getBytes(StandardCharsets.US_ASCII)));
    Repository repo = Repository.get(context);
    synchronized (repo) {
      State state = repo.load();
      if (state.event(id) == null) {
        State next = latest.plan.confirm(state, profile(r), id, latest.choice, Time.now());
        repo.save(next, state.revision, false);
      } else if (!state.event(id).active()
          || state.event(id).start != latest.plan.start(latest.choice)) {
        throw new IllegalStateException("本机行程已有修改，未覆盖原记录");
      }
    }
    Reminders.reconcile(context, true);
    return request("saved", latest, new JsonObject());
  }
}
