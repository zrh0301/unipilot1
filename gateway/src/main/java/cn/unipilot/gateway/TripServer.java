package cn.unipilot.gateway;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * Single-instance coordinator. Only a ciphertext, anonymous votes and capability hashes persist.
 */
public final class TripServer implements AutoCloseable {
  private static final Gson JSON = new Gson();
  private static final long TTL = 7L * 24 * 60 * 60 * 1000;
  private final Path directory;
  private final HttpServer http;
  private final ExecutorService workers = Executors.newFixedThreadPool(4);
  private final Map<String, Room> rooms = new HashMap<>();

  private static final class Member {
    String votes;
    int ballot = 1;
    boolean agreed, saved;
  }

  private static final class Request {
    String invite, op, box, votes;
    int total, version, choice = -1, size, ballot;
  }

  private static final class Room {
    String box, owner;
    long expires;
    int total, size, version = 1, planVersion = 1, choice = -1;
    Map<String, Member> members = new LinkedHashMap<>();

    int agreements() {
      return (int) members.values().stream().filter(m -> m.agreed).count();
    }

    boolean done() {
      return agreements() == total;
    }

    int replies() {
      return (int) members.values().stream().filter(m -> m.votes != null).count();
    }

    void reset(boolean clear) {
      version++;
      choice = -1;
      for (Member m : members.values()) {
        m.agreed = false;
        if (clear) {
          m.votes = null;
          m.ballot++;
        }
      }
    }

    List<Integer> ranked() {
      List<Integer> options = new ArrayList<>();
      if (replies() != total) return options;
      int[] scores = new int[size];
      outer:
      for (int i = 0; i < size; i++) {
        for (Member m : members.values()) {
          char v = m.votes.charAt(i);
          if (v == '0') continue outer;
          scores[i] += v - '1';
        }
        options.add(i);
      }
      options.sort(Comparator.comparingInt(i -> -scores[i]));
      return options;
    }

    void proposal(Request q) {
      require(
          q.size >= 1 && q.size <= 75 && q.box != null && q.box.matches("[A-Za-z0-9_-]{40,4096}"),
          400);
      size = q.size;
      box = q.box;
    }

    void apply(String who, Request q) {
      if ("join".equals(q.op) && !members.containsKey(who)) {
        require(members.size() < total, 409);
        members.put(who, new Member());
        return;
      }
      Member me = members.get(who);
      require(me != null, 403);
      if ("read".equals(q.op) || "join".equals(q.op)) return;
      // A peer voting does not invalidate my open questionnaire. A new proposal,
      // a departure or a newer answer of my own invalidates it immediately.
      if ("vote".equals(q.op)) require(q.ballot == me.ballot, 409);
      else require(q.version == version, 409);
      if ("saved".equals(q.op)) {
        require(done(), 409);
        me.saved = true;
        return;
      }
      if ("agree".equals(q.op) && me.agreed && choice == q.choice) return;
      require(!done(), 409);
      switch (q.op) {
        case "vote":
          require(q.votes != null && q.votes.length() == size && q.votes.matches("[012]+"), 400);
          if (!q.votes.equals(me.votes)) {
            reset(false);
            me.votes = q.votes;
            me.ballot++;
          }
          break;
        case "revise":
          proposal(q);
          planVersion++;
          reset(true);
          break;
        case "agree":
          require((choice == -1 || choice == q.choice) && ranked().contains(q.choice), 409);
          choice = q.choice;
          me.agreed = true;
          break;
        case "withdraw":
          if (me.agreed) {
            me.agreed = false;
            if (agreements() == 0) choice = -1;
            version++;
          }
          break;
        case "leave":
          if (owner.equals(who)) members.clear();
          else {
            members.remove(who);
            reset(true);
          }
          break;
        default:
          throw new Failure(400);
      }
    }

    JsonObject view(String who) {
      Member m = members.get(who);
      JsonObject out = new JsonObject();
      if (m == null) return out;
      out.addProperty("version", version);
      out.addProperty("ballot", m.ballot);
      out.addProperty("planVersion", planVersion);
      out.addProperty("box", box);
      out.addProperty("size", size);
      out.addProperty("expires", expires);
      out.addProperty("total", total);
      out.addProperty("joined", members.size());
      out.addProperty("replies", replies());
      out.addProperty("agreements", agreements());
      out.addProperty("savedCount", members.values().stream().filter(v -> v.saved).count());
      out.addProperty("owner", owner.equals(who));
      out.addProperty("agreed", m.agreed);
      out.addProperty("saved", m.saved);
      out.addProperty("mine", m.votes);
      out.addProperty("choice", choice);
      out.add("ranked", JSON.toJsonTree(ranked()));
      return out;
    }
  }

  private static class Failure extends RuntimeException {
    final int status;

    Failure(int status) {
      this.status = status;
    }
  }

  private static void require(boolean ok, int code) {
    if (!ok) throw new Failure(code);
  }

  private static String tag(String value) {
    return HexFormat.of().formatHex(sha256(value.getBytes(StandardCharsets.US_ASCII)));
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (java.security.NoSuchAlgorithmException ex) {
      throw new AssertionError(ex);
    }
  }

  public TripServer(Path dir, int port) throws IOException {
    this.directory = Files.createDirectories(dir);
    try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.json")) {
      for (Path p : files) {
        String name = p.getFileName().toString();
        if (name.matches("[a-f0-9]{64}\\.json"))
          rooms.put(name.substring(0, 64), JSON.fromJson(Files.readString(p), Room.class));
      }
    }
    cleanup();
    http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
    http.setExecutor(workers);
    http.createContext("/v1/trips", this::handle);
  }

  public int port() {
    return http.getAddress().getPort();
  }

  private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor();

  public void start() {
    http.start();
    sweeper.scheduleAtFixedRate(
        () -> {
          try {
            cleanup();
          } catch (IOException e) {
            System.err.println("Trip cleanup failed");
          }
        },
        1,
        1,
        TimeUnit.HOURS);
  }

  @Override
  public void close() {
    sweeper.shutdownNow();
    http.stop(0);
    workers.shutdownNow();
  }

  private synchronized void cleanup() throws IOException {
    var it = rooms.entrySet().iterator();
    while (it.hasNext()) {
      var e = it.next();
      if (e.getValue().expires <= System.currentTimeMillis()) {
        Files.deleteIfExists(directory.resolve(e.getKey() + ".json"));
        it.remove();
      }
    }
  }

  private synchronized JsonObject process(Request q, String who) throws IOException {
    require(
        q != null && q.op != null && q.invite != null && q.invite.matches("[A-Za-z0-9_-]{22}"),
        400);
    String id = tag(q.invite);
    Room old = rooms.get(id);
    Room r;
    if (old != null) require(old.expires > System.currentTimeMillis(), 410);
    if ("create".equals(q.op)) {
      if (old != null) {
        require(who.equals(old.owner), 409);
        return old.view(who);
      }
      require(rooms.size() < 1000, 429);
      require(q.total >= 2 && q.total <= 4, 400);
      r = new Room();
      r.total = q.total;
      r.owner = who;
      r.proposal(q);
      r.expires = System.currentTimeMillis() + TTL;
      r.members.put(who, new Member());
    } else {
      require(old != null, 404);
      if ("read".equals(q.op)) {
        require(old.members.containsKey(who), 403);
        return old.view(who);
      }
      // Mutate a copy so a failed write never publishes half a transition.
      r = JSON.fromJson(JSON.toJson(old), Room.class);
      r.apply(who, q);
    }
    Path path = directory.resolve(id + ".json");
    if (r.members.isEmpty()) {
      Files.deleteIfExists(path);
      rooms.remove(id);
    } else {
      Path tmp = Files.createTempFile(directory, "trip-", ".tmp");
      try {
        Files.writeString(tmp, JSON.toJson(r));
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(tmp);
      }
      rooms.put(id, r);
    }
    return r.view(who);
  }

  private void handle(HttpExchange x) throws IOException {
    int status = 200;
    String response = "{}";
    try {
      require(
          x.getRequestMethod().equals("POST") && x.getRequestURI().toString().equals("/v1/trips"),
          405);
      String auth = x.getRequestHeaders().getFirst("Authorization");
      require(auth != null && auth.matches("Bearer [a-zA-Z0-9_-]{43}"), 401);
      byte[] bytes = x.getRequestBody().readNBytes(8193);
      require(bytes.length <= 8192, 413);
      Request request = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), Request.class);
      response = JSON.toJson(process(request, tag(auth.substring(7))));
    } catch (Failure ex) {
      status = ex.status;
    } catch (JsonParseException | IllegalArgumentException ex) {
      status = 400;
    } catch (IOException ex) {
      status = 500;
    }
    byte[] data = response.getBytes(StandardCharsets.UTF_8);
    try (x) {
      x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
      x.getResponseHeaders().set("Cache-Control", "no-store");
      x.sendResponseHeaders(status, data.length);
      x.getResponseBody().write(data);
    }
  }

  public static void main(String[] args) throws Exception {
    var s =
        new TripServer(
            Path.of(System.getenv().getOrDefault("UNIPILOT_TRIP_DIR", ".local/trips")),
            Integer.parseInt(System.getenv().getOrDefault("UNIPILOT_TRIP_PORT", "8790")));
    Runtime.getRuntime().addShutdownHook(new Thread(s::close));
    s.start();
    System.out.println("UniPilot trips listening on 127.0.0.1:" + s.port());
  }
}
