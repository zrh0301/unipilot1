package cn.unipilot.core;

import java.util.regex.Pattern;

/**
 * Offline, irreversible text masks. This is a heuristic, so the app also previews the final
 * payload.
 */
public final class PrivacyFilter {
  private final Pattern pattern;
  private final String replacement;

  private PrivacyFilter(String regex, String label) {
    pattern = Pattern.compile(regex);
    replacement = "【" + label + "】";
  }

  private static final String SURNAME =
      "(?!周[一二三四五六日天末数次期报会边]|于[今明后]|高数|高铁|白天|夏天|苏州|郑州|宁波|黄山|武汉|温州|石家庄|长沙|成都|钟点|方向|方式|时间|学生|出发|课程|任务|工作|北京|上海)"
          + "(?:欧阳|司马|上官|诸葛|慕容|[赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏窦章云苏潘葛范彭鲁韦马苗方任袁柳唐罗薛伍于傅齐康毛邵汪黄萧宋庞熊纪舒屈项董梁杜阮蓝闵季贾江颜郭林钟徐邱高夏蔡田樊胡霍万卢莫房丁邓洪包崔陆程邢裴肖曾彭叶谭尹姚段孟顾龙赖黎严侯戴白余廖邹邝龚覃雷武乔汤郝石易宁温贺敖卓翟付])";
  private static final String END =
      "(?=$|[^\\p{IsHan}]|同学|老师|先生|女士|教授|一起|和|去|的|在|住|家|电话|手机|明天|今天|约|参加|开会|联系|见面|吃饭|帮|说|要|有|同|下|将|能|需要|想|也|就|于|周[一二三四五六日])";
  private static final PrivacyFilter[] RULES = {
    new PrivacyFilter("UP1[.][A-Za-z0-9_-]{43}", "口令"),
    new PrivacyFilter("(?i)https?://[^\\s，。；、<>\"\\\\]{1,1024}", "链接"),
    new PrivacyFilter(
        "(?i)(?:手机号码?|手机|联系电话|电话号码?|电话|座机|联系方式|tel(?:ephone)?|phone)\\s*[:：是为]?\\s*[+()\\d][\\d"
            + " \\-()]{5,24}\\d",
        "号码"),
    new PrivacyFilter(
        "(?i)(?:sk-[\\w-]{12,}+|(?:api[_"
            + " -]?key|密码|验证码|邀请码|房间码|微信号?|学号|工号|身份证号?|QQ号?|护照号)\\s*[:：=为是]?\\s*[a-z0-9_.@-]{4,})",
        "账号"),
    new PrivacyFilter("(?i)[a-z0-9._%+\\-]{1,100}@[a-z0-9.\\-]{1,180}\\.[a-z]{2,24}", "邮箱"),
    new PrivacyFilter("(?<!\\d)(?:\\d[ -]?){14,18}[\\dXx](?!\\d)", "证件"),
    new PrivacyFilter(
        "(?<!\\d)(?:\\+?86[ .-]?)?1[3-9](?:[\\s.\\-]?\\d){9}(?!\\d)|(?:\\+\\d{1,3}["
            + " -]?)?\\(?0\\d{2,3}\\)?[ -]?\\d{7,8}(?!\\d)|(?<!\\d)(?:\\+\\d{1,3}["
            + " -]?)?\\(?\\d{3}\\)?[ -]\\d{3}["
            + " -]\\d{4}(?!\\d)|(?<!\\d)\\d{8,14}(?!\\d)|[零〇一二三四五六七八九幺]{7,}",
        "号码"),
    new PrivacyFilter(
        "(?:我家在|住在|家住|住址(?!】)|住所|家庭地址|收货地址|居住地|详细地址|通讯地址|家庭住址|地址(?:[:：]|是|为))\\s*[:：为是]?\\s*[^，,；;。!?！？\\n"
            + "\"\\\\]{1,120}",
        "住址"),
    new PrivacyFilter(
        "[\\p{IsHan}]{2,32}(?:路|街|道|巷|弄|村|小区|花园|公寓|宿舍)\\s*[甲乙丙丁A-Za-z0-9一二三四五六七八九十百零-]{1,10}(?:号|栋|幢|室|楼|单元|弄)(?:[\\p{IsHan}0-9A-Za-z"
            + " -]{0,32}(?:室|楼|号|栋|幢|单元|层|座)|[0-9-]{2,8})?",
        "住址"),
    new PrivacyFilter(
        "[\\p{IsHan}]{2,20}(?:小区|公寓|宿舍|花园|家园)[A-Za-z0-9一二三四五六七八九十百零-]{1,10}(?:栋|号楼|楼|幢|单元|室)?(?:[\\d\\-]{1,8}(?:室|单元|层|号)?){0,3}",
        "住址"),
    new PrivacyFilter(
        "(?i)\\b\\d{1,6} +(?:[a-z.-]+"
            + " +){1,5}(?:st(?:reet)?|road|rd|ave(?:nue)?|blvd|lane|drive)\\b(?:[ ,.#]*(?:apt|unit)"
            + " *[\\w-]+)?",
        "住址"),
    new PrivacyFilter(
        "(?i)(?:姓名|名字叫|我叫|我的名字是|名字是|负责人|报名人|申请人|紧急联系人|联系人|收件人|患者|真实姓名|学生姓名|教师姓名|昵称|my name is|full"
            + " name|name\\s*[:=])\\s*[:：为是叫]?\\s*(?:[\\p{IsHan}·]{2,12}?"
            + END
            + "|[a-z][a-z'-]{1,30}(?: +[a-z][a-z'-]{1,30}){0,3})",
        "姓名"),
    new PrivacyFilter("(?<![a-zA-Z])[A-Z][a-z]{1,25} +[A-Z][a-z]{1,25}(?![a-zA-Z])", "姓名"),
    new PrivacyFilter(
        "(?:^|(?<=[^\\p{IsHan}]|和|跟|找|约|给|叫|请|与|是|由|向|去|接|陪|邀|见|让|问|的|人|喊|友|伴|系|为|：|同|请|找))"
            + SURNAME
            + "[\\p{IsHan}]{1,2}?"
            + END,
        "姓名"),
    new PrivacyFilter(
        "(?:小|老|阿)" + SURNAME + END + "|" + SURNAME + "[\\p{IsHan}]{0,2}?(?=同学|老师|先生|女士|教授)", "姓名")
  };

  public static String mask(String source) {
    if (source == null || source.isEmpty()) return source;
    StringBuilder cleaned = new StringBuilder(source.length());
    for (int i = 0; i < source.length(); i++) {
      char c = source.charAt(i);
      if (Character.getType(c) == Character.FORMAT) continue;
      if (c >= '０' && c <= '９'
          || c >= 'Ａ' && c <= 'Ｚ'
          || c >= 'ａ' && c <= 'ｚ'
          || c == '＠'
          || c == '－'
          || c == '．'
          || c == '＋') c -= 0xfee0;
      cleaned.append(Character.isSpaceChar(c) ? ' ' : c);
    }
    String s = cleaned.toString();
    for (PrivacyFilter rule : RULES) s = rule.pattern.matcher(s).replaceAll(rule.replacement);
    return s;
  }
}
