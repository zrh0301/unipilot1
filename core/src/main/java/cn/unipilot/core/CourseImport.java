package cn.unipilot.core;

import cn.unipilot.core.Model.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;

/** Explicit occurrences only. Unsupported recurrences never silently become single classes. */
public final class CourseImport {
  public final List<Fixed> courses = new ArrayList<>();
  public int skipped;
  private final long revision;

  private CourseImport(State state) {
    revision = state.revision;
  }

  private static final Pattern ROW =
      Pattern.compile(
          "^(.*?)\\s*(20\\d{2}[-/年]\\d{1,2}[-/月]\\d{1,2}日?)\\s+([0-2]?\\d[:：]\\d{2})\\s*(?:至|到|[-—–~～])\\s*([0-2]?\\d[:：]\\d{2})\\s*(.*)$");

  private void candidate(State db, String title, long start, long end, long now) {
    if (title.isEmpty()
        || title.length() > 100
        || end <= start
        || start <= now
        || end - start > 1440
        || courses.size() >= 100) {
      skipped++;
      return;
    }
    Window block = new Window(start, end);
    if (!ContextHub.conflict(db, block, null).isEmpty()) {
      skipped++;
      return;
    }
    for (Fixed f : courses)
      if (f.window.overlaps(block)) {
        skipped++;
        return;
      }
    courses.add(new Fixed(title, block));
  }

  public static CourseImport read(String text, State db, long now) {
    if (text.length() > 300000) throw new IllegalArgumentException("课表内容过长，请分批导入");
    CourseImport result = new CourseImport(db);
    if (text.contains("BEGIN:VCALENDAR")) {
      String expanded = text.replace("\r\n", "\n").replaceAll("\n[ \\t]", "");
      Matcher sections =
          Pattern.compile("(?ms)^BEGIN:VEVENT\\s*$(.*?)^END:VEVENT\\s*$").matcher(expanded);
      while (sections.find()) {
        try {
          String section = sections.group(1);
          if (Pattern.compile(
                  "(?m)^(RRULE|RDATE|EXDATE|RECURRENCE-ID|STATUS:CANCELLED|DURATION)[:;\\r\\n]?")
              .matcher(section)
              .find()) {
            result.skipped++;
            continue;
          }
          String name = property(section, "SUMMARY").replace("\\,", ",").replace("\\n", " ");
          result.candidate(db, name, ical(section, "DTSTART"), ical(section, "DTEND"), now);
        } catch (IllegalArgumentException | DateTimeException ex) {
          result.skipped++;
        }
      }
    } else {
      for (String line : text.split("\\R")) {
        if (line.trim().isEmpty()) continue;
        Matcher row = ROW.matcher(line.trim());
        if (!row.matches() || line.contains("每周") || line.contains("单周") || line.contains("双周")) {
          result.skipped++;
          continue;
        }
        try {
          NoticeParser.Draft fields =
              new NoticeParser()
                  .parse(
                      row.group(2) + " " + row.group(3) + " 至 " + row.group(4),
                      Collections.emptyList());
          String title = (row.group(1) + " " + row.group(5)).trim();
          result.candidate(db, title, Time.parse(fields.start), Time.parse(fields.end), now);
        } catch (IllegalArgumentException | DateTimeException ex) {
          result.skipped++;
        }
      }
    }
    result.courses.sort(Comparator.comparingLong(x -> x.window.start));
    return result;
  }

  private static String property(String section, String key) {
    Matcher m = Pattern.compile("(?m)^" + key + "(?:;[^:\\r\\n]*)?:(.+)$").matcher(section);
    if (!m.find()) throw new IllegalArgumentException();
    return m.group(1).trim();
  }

  private static long ical(String section, String key) {
    Matcher m =
        Pattern.compile(
                "(?m)^"
                    + key
                    + "(?:;TZID=(Asia/Shanghai|Asia/Hong_Kong|UTC))?:(\\d{8}T\\d{6})(Z?)$")
            .matcher(section);
    if (!m.find()) throw new IllegalArgumentException();
    ZoneId zone =
        "Z".equals(m.group(3))
            ? ZoneOffset.UTC
            : m.group(1) == null ? Time.ZONE : ZoneId.of(m.group(1));
    LocalDateTime t =
        LocalDateTime.parse(
            m.group(2),
            DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
                .withResolverStyle(ResolverStyle.STRICT));
    if (t.getSecond() != 0) throw new IllegalArgumentException();
    return t.atZone(zone).toEpochSecond() / 60;
  }

  public long revision() {
    return revision;
  }

  public void save(State db, Set<Integer> chosen, String source, long now) {
    if (db.revision != revision || chosen.isEmpty())
      throw new IllegalArgumentException("请刷新后选择要导入的课程");
    List<Fixed> copy = new ArrayList<>();
    for (int i : chosen) {
      Fixed f = courses.get(i).copy();
      if (f.window.start <= now || !ContextHub.conflict(db, f.window, null).isEmpty())
        throw new IllegalArgumentException("已有课程冲突或开始，请重新导入");
      f.source = source;
      f.confirmed = now;
      copy.add(f);
    }
    db.fixed.addAll(copy);
    db.log("从" + source + "确认了 " + copy.size() + " 个课程时段", now);
  }
}
