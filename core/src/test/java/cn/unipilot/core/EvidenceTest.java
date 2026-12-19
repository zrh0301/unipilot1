package cn.unipilot.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class EvidenceTest {
  @Test
  public void explicitChineseDateCanBeNormalized() {
    String raw = "2027年1月6日 18:00 至 19:00 在东区";
    Evidence.requireExplicitDate("2027-01-06 18:00", raw, raw);
  }

  @Test
  public void exactIsoDateCanBeNormalized() {
    Evidence.requireExplicitDate("2027-01-06 18:00", "2027-01-06 18:00", "通知：2027-01-06 18:00");
  }

  @Test
  public void relativeDateCannotAcquireInventedYear() {
    assertThrows(
        IllegalArgumentException.class,
        () -> Evidence.requireExplicitDate("2027-01-06 18:00", "明天18:00", "明天18:00"));
  }

  @Test
  public void aDifferentYearIsNotEvidence() {
    assertThrows(
        IllegalArgumentException.class,
        () -> Evidence.requireExplicitDate("2028-01-06 18:00", "2027年1月6日18:00", "2027年1月6日18:00"));
  }

  @Test
  public void anInventedQuoteIsNotEvidence() {
    assertThrows(IllegalArgumentException.class, () -> Evidence.requireQuote("完整课表", "例会提前"));
  }
}
