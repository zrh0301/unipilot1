package cn.unipilot.app;

import java.net.SocketTimeoutException;

final class AssistantErrors {
  enum Stage {
    CALENDAR,
    MODEL,
    WEATHER,
    PLANNING
  }

  private AssistantErrors() {}

  static String describe(Exception error, Stage stage) {
    if (error instanceof UploadReview.Cancelled || error instanceof LocalOcr.Failure)
      return error.getMessage();
    if (stage == Stage.CALENDAR) return "本机日程暂时没有读出来。这次没有新增或修改安排，请稍后重试。";
    if (stage == Stage.PLANNING) return "模型已经回复，但本机没有完成排程。已有日程保留，请点重新规划。";
    boolean weather = stage == Stage.WEATHER;
    String service = weather ? "天气服务" : "模型服务";
    String suffix = weather ? "模型已理解的事项还在，可以稍后重新查天气，也可以告诉我改成室内活动。" : "这次没有改动日程，你可以重试。";
    if (error instanceof Network.HttpFailure) {
      int status = ((Network.HttpFailure) error).status;
      if (status == 401) return service + "认证失败（HTTP 401），请检查密钥是否有效。" + suffix;
      if (status == 403) return service + "拒绝访问（HTTP 403），请检查接口权限或账户状态。" + suffix;
      if (status == 429) return service + "限流或额度受限（HTTP 429），请稍后重试或查看账户用量。" + suffix;
      if (status >= 500) return service + "暂时故障（HTTP " + status + "）。" + suffix;
      return service + "未接受这次请求（HTTP " + status + "）。" + suffix;
    }
    if (error instanceof SocketTimeoutException) return "等待" + service + "回复超时。" + suffix;
    if (error instanceof SecretaryCloud.ReplyFailure) return error.getMessage();
    if (error instanceof Network.ResponseFailure) return service + "已经响应，但返回内容不完整。" + suffix;
    if (!weather && error instanceof IllegalStateException) return "模型配置暂不可用，请在设置页检查接口、模型名和密钥。";
    return weather ? "模型已经回复，但天气暂时没查到。" + suffix : "暂时没能连接模型服务。" + suffix;
  }
}
