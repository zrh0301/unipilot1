package cn.unipilot.core;

import java.util.regex.*;

public final class TravelAgent {
  private TravelAgent() {}

  public static String destination(String s) {
    Matcher m =
        Pattern.compile(
                "(?:去|前往|到达|目的地[为是：:]?)\\s*([\\p{IsHan}A-Za-z0-9]{2,22}?(?:机场|火车站|高铁站|汽车站|地铁站|图书馆|体育馆|博物馆|公园|校区|教学楼|操场|运动场|大礼堂|报告厅|实验室|车站|东站|西站|南站|北站))")
            .matcher(s);
    if (m.find()) return m.group(1);
    Matcher simple = Pattern.compile("(?:去|前往|到达)(操场|公园|图书馆|体育馆|博物馆|实验室|机场|学校|火车站|高铁站)").matcher(s);
    return simple.find() ? simple.group(1) : "";
  }

  public static String purpose(String s) {
    String destination = destination(s);
    if (destination.isEmpty()) return "";
    return "前往" + destination;
  }
}
