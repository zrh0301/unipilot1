package cn.unipilot.core;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

/**
 * Provenance checks do not establish semantic correctness. The user must review every model
 * proposal.
 */
public final class Evidence {
  private Evidence() {}

  public static void requireQuote(String quote, String approvedText) {
    if (quote == null
        || quote.trim().isEmpty()
        || approvedText == null
        || !approvedText.contains(quote)) throw new IllegalArgumentException("模型的原句依据不完整，请手工核对");
  }

  public static void requireExplicitDate(String normalized, String quote, String approvedText) {
    requireQuote(quote, approvedText);
    LocalDateTime date = LocalDateTime.parse(normalized, Time.INPUT);
    String pattern =
        "(?<!\\d)"
            + date.getYear()
            + "\\s*[-/年]\\s*0?"
            + date.getMonthValue()
            + "\\s*[-/月]\\s*0?"
            + date.getDayOfMonth()
            + "(?:日|(?=\\D|$))";
    if (!Pattern.compile(pattern).matcher(quote).find())
      throw new IllegalArgumentException("模型时间缺少可核对的完整日期，请手动填写。不会替转发内容猜测年份。");
    String clock =
        "(?<!\\d)0?"
            + date.getHour()
            + "\\s*[:：]\\s*"
            + String.format(java.util.Locale.ROOT, "%02d", date.getMinute())
            + "(?!\\d)";
    if (!Pattern.compile(clock).matcher(quote).find())
      throw new IllegalArgumentException("模型时间与原文钟点不符，请手动核对");
  }
}
