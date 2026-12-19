package cn.unipilot.core;

import java.time.*;
import java.time.format.*;

public final class Time {
  public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  public static final DateTimeFormatter INPUT =
      DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT);

  private Time() {}

  public static long now() {
    return Math.floorDiv(System.currentTimeMillis(), 60000);
  }

  public static long parse(String s) {
    return LocalDateTime.parse(s.trim(), INPUT).atZone(ZONE).toEpochSecond() / 60;
  }

  public static long at(LocalDate d, int h, int m) {
    return d.atTime(h, m).atZone(ZONE).toEpochSecond() / 60;
  }

  public static String format(long m) {
    return Instant.ofEpochSecond(Math.multiplyExact(m, 60)).atZone(ZONE).format(INPUT);
  }

  public static String clock(long m) {
    return format(m).substring(11);
  }

  public static LocalDate today() {
    return LocalDate.now(ZONE);
  }
}
