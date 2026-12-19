package cn.unipilot.core;

import com.google.gson.*;
import java.util.*;

/** Open-Meteo reports precipitation accumulated over the preceding hour. */
public final class RainForecast {
  public static final int MAX_AGE_MINUTES = 60, RISK_PERCENT = 50;
  public final long fetched;
  public final String city;
  public final double latitude, longitude;
  private final Map<Long, Integer> risk = new HashMap<>();

  public RainForecast(String city, double lat, double lon, long at) {
    if (city == null
        || city.trim().isEmpty()
        || !Double.isFinite(lat)
        || !Double.isFinite(lon)
        || Math.abs(lat) > 90
        || Math.abs(lon) > 180) throw new IllegalArgumentException("请重新选择预报城市");
    this.city = city;
    latitude = lat;
    longitude = lon;
    fetched = at;
  }

  public static RainForecast read(JsonObject json, String place, double lat, double lon, long now) {
    if (json.get("utc_offset_seconds").getAsInt() != 28800)
      throw new IllegalArgumentException("预报时区与北京时间不符");
    JsonObject h = json.getAsJsonObject("hourly");
    JsonArray times = h.getAsJsonArray("time"),
        mm = h.getAsJsonArray("precipitation"),
        prob = h.getAsJsonArray("precipitation_probability"),
        codes = h.getAsJsonArray("weather_code");
    int n = times.size();
    if (n < 2 || n > 400 || mm.size() != n || prob.size() != n || codes.size() != n)
      throw new IllegalArgumentException("逐小时天气数据不完整");
    RainForecast result = new RainForecast(place, lat, lon, now);
    for (int i = 0; i < n; i++) {
      long hour = Time.parse(times.get(i).getAsString().replace('T', ' '));
      if (hour % 60 != 0 || result.risk.containsKey(hour))
        throw new IllegalArgumentException("预报时刻不正确");
      if (mm.get(i).isJsonNull() || prob.get(i).isJsonNull() || codes.get(i).isJsonNull()) continue;
      double amount = mm.get(i).getAsDouble(),
          chance = prob.get(i).getAsDouble(),
          code = codes.get(i).getAsDouble();
      if (!(amount >= 0
          && chance >= 0
          && chance <= 100
          && code >= 0
          && code <= 99
          && code == Math.rint(code))) continue;
      // Only clear, partly cloudy or overcast hours qualify. Avoid fog, thunderstorms and snow too.
      result.risk.put(hour, amount > 0 || code > 3 ? 100 : (int) Math.ceil(chance));
    }
    return result;
  }

  public int risk(long start, long end, long now) {
    if (end <= start || now < fetched || now - fetched > MAX_AGE_MINUTES) return -1;
    int worst = 0;
    for (long h = Math.floorDiv(start, 60) * 60;
        h <= Math.floorDiv(end - 1, 60) * 60 + 60;
        h += 60) {
      Integer p = risk.get(h);
      if (p == null) return -1;
      worst = Math.max(worst, p);
    }
    return worst;
  }

  public static boolean dry(int risk) {
    return risk >= 0 && risk < RISK_PERCENT;
  }

  public String explain(int risk) {
    if (risk < 0) return "预报不完整或已过期，暂缓户外活动";
    if (!dry(risk)) return "可能有降水、雾或雷暴，建议改期或改室内运动";
    return "时段内无预报降水，降水概率最高 " + risk + "%";
  }
}
