package cn.unipilot.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class PrivacyFilterTest {
  @Test
  public void redactsCommonIdentifyingInformationWithoutChangingSource() {
    String input = "我叫张三，和李四一起见王小明，电话 +86 138 0000 1234，住在北京市海淀区学院路12号楼301室。明天14:30去图书馆。";
    String masked = PrivacyFilter.mask(input);
    for (String secret : new String[] {"张三", "李四", "王小明", "138", "学院路", "301室"})
      assertFalse(masked, masked.contains(secret));
    assertTrue(masked.contains("14:30去图书馆"));
    assertEquals(masked, PrivacyFilter.mask(masked));
  }

  @Test
  public void masksIndividualFieldsAndPreservesScheduleTerms() {
    for (String value :
        new String[] {
          "138-0000-4567",
          "１３８００００１２３４",
          "138\u200b00004567",
          "010-12345678",
          "student+test@example.org",
          "11010120000101001X",
          "110101 20000101 001X",
          "6222-8888-1234-5678",
          "电话号码是 138 0000 1234",
          "地址是柳园北路 520 号",
          "姓名：欧阳明月",
          "住址：幸福花园2栋201",
          "学号A12345678",
          "UP1." + "a".repeat(43),
          "John Smith",
          "123 Green Street",
          "上海市虹口区和平路106号",
          "sk-" + "a".repeat(30)
        }) {
      assertTrue(
          value + " -> " + PrivacyFilter.mask(value), PrivacyFilter.mask(value).matches("【[^】]+】"));
    }
    String text = "周六 2027-05-15 14:30 到教学楼A101，复习高数 90 分钟，预算 100 元。";
    assertEquals(text, PrivacyFilter.mask(text));
  }

  @Test
  public void masksDottedDemoKeysWithoutRemovingAdjacentPlans() {
    String synthetic = "sk-sp-" + "A.demo.segment_" + "x-y".repeat(12);
    assertEquals("【账号】，明天 14:00 读论文", PrivacyFilter.mask(synthetic + "，明天 14:00 读论文"));
  }

  @Test
  public void coversLastLineOfLargeFile() {
    String value = "学习任务".repeat(14990) + "\n姓名：张三，电话13800001234";
    String safe = PrivacyFilter.mask(value);
    assertFalse(safe.contains("张三"));
    assertFalse(safe.contains("13800001234"));
  }
}
