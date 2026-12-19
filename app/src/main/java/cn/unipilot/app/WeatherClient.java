package cn.unipilot.app;

import cn.unipilot.core.*;
import cn.unipilot.core.Model.*;
import com.google.gson.*;
import java.net.URLEncoder;
import java.util.*;

final class WeatherClient {
  static final class City {
    final String name;
    final double lat, lon;

    City(String name, double latitude, double longitude) {
      this.name = name;
      lat = Math.rint(latitude * 100) / 100;
      lon = Math.rint(longitude * 100) / 100;
    }

    public String toString() {
      return name + "  ·  " + lat + ", " + lon;
    }
  }

  private WeatherClient() {}

  static List<City> cities(String name) throws Exception {
    if (name.length() > 30 || !name.matches("[\\p{IsHan}A-Za-z .-]{2,30}"))
      throw new IllegalArgumentException("只填写城市名称，例如“北京”");
    String query = URLEncoder.encode(name.replaceFirst("市$", ""), "UTF-8");
    JsonObject response =
        Network.weather(
            "https://geocoding-api.open-meteo.com/v1/search?name="
                + query
                + "&count=6&language=zh&format=json",
            false);
    List<City> results = new ArrayList<>();
    if (response.has("results"))
      for (JsonElement item : response.getAsJsonArray("results")) {
        JsonObject o = item.getAsJsonObject();
        String region = o.has("admin1") ? o.get("admin1").getAsString() : "";
        String country = o.has("country") ? o.get("country").getAsString() : "";
        results.add(
            new City(
                country + " " + region + " " + o.get("name").getAsString(),
                o.get("latitude").getAsDouble(),
                o.get("longitude").getAsDouble()));
      }
    if (results.isEmpty()) throw new IllegalArgumentException("没有查到这个城市，请尝试城市名或拼音，例如 Beijing");
    return results;
  }

  static String forecastUrl(City city) {
    return "https://api.open-meteo.com/v1/forecast?latitude="
        + city.lat
        + "&longitude="
        + city.lon
        + "&hourly=precipitation,precipitation_probability,weather_code&timezone=Asia%2FShanghai&forecast_days=8";
  }

  static RainForecast query(City city, boolean brief) throws Exception {
    return RainForecast.read(
        Network.weather(forecastUrl(city), brief), city.name, city.lat, city.lon, Time.now());
  }

  static String reminderText(Event e) {
    Origin info = e.origin;
    if (info == null || !info.weather) return "";
    if (!info.refreshWeather) return "请先核实天气再出门";
    try {
      RainForecast forecast = query(new City(info.city, info.latitude, info.longitude), true);
      int risk = forecast.risk(Math.max(e.departure(), Time.now()), e.end, Time.now());
      return RainForecast.dry(risk) ? "当前预报适宜，请留意现场天气" : forecast.explain(risk);
    } catch (Exception ex) {
      return "天气复查失败，出门前请自行核实";
    }
  }
}
