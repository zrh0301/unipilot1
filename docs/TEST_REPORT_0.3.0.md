# UniPilot 0.3.0 对话与日程验证

本轮将日常界面改成“对话”和“日程”两页。配置、资料导入与 QQ 收件通过右上角菜单进入。模型对话使用预置的阿里云 qwen3.8-flash。

共 128 项独立测试通过，失败、错误与跳过为零。核心 80 项，QQ 网关 22 项，Android 26 项。Android demo lint 未报告问题。[完整套件记录](validation/secretary-0.3.0-build.json)取自本次 JUnit XML。

已完成的主要验证如下。

- 首页只有消息、输入框、语音、发送和两页导航。发送直接请求模型，自动追问后可以在下一句补充时长，一次生成两项安排。
- 整份建议在确认前没有写入活动或提醒。用户回复“就这样安排”后一次保存两项，并生成各自的提醒。该确认不会再次请求模型。
- 点击日程空闲块后自动回到对话并携带范围。90 分钟任务安排在选中的 10:00 至 12:00 内。重启 Activity 后保留对话，已确认任务没有再次创建。
- 断网时问题保留，重试沿用上下文。私人课程名称、本机日程详情及密钥未进入模型请求。
- 固定活动优先排入，灵活任务避开课程、路程和任务工作块。整组排不下时不会部分写入。已有日程变化或提醒时间已过会要求重新核对。
- 真实模型接口两次返回 HTTP 200。第一轮把高数 60 分钟和报告 90 分钟识别为两件事，第二轮把高数改为 45 分钟并保留报告 90 分钟。捕获结果通过相同解析及本地排程代码回放。[接口记录](validation/secretary-0.3.0-live.json)包含合成文本与响应，没有凭据。

[演示 APK](../dist/UniPilot-0.3.0-demo.apk) 的包名是 cn.unipilot.app.demo，versionCode 5，minSdk 26，targetSdk 36。沿用先前演示凭据。SHA-256 为 27632bb94b4d0f81d2d041363055e94007dc93681242492cacbc683037d15f02。

以下图片由 Robolectric SDK 34 的原生图形渲染生成，尺寸 393 × 851，用于核对布局，不代表真机截图。

![对话首页](screenshots/0.3.0/chat-empty.png)

![对话中的日程建议](screenshots/0.3.0/chat-plan.png)

![日程与可点击空档](screenshots/0.3.0/calendar.png)

聊天记录通过现有 AES-GCM 设置存储在本机。测试以临时密钥替代 Android 硬件密钥源。语音识别、真实锁屏通知、重启及厂商省电策略仍需真机验证。保留 Android 兼容 API 与 Gradle 弃用提示，Robolectric 中的 Invalid ID 提示未造成测试失败。一次完整构建进程在完成测试和 assemble 后被中断，已单独重跑 lint 和 assemble 核对结果。

灵活安排默认在指定日期的 08:00–22:00 内选空档，可以在对话中指定其他范围。雨天筛选沿用现有天气规则。默认提前 10 分钟提醒，可直接在聊天里修改。

~~~bash
./gradlew :core:test :gateway:test :app:testDemoUnitTest :app:assembleDemo :app:lintDemo --offline
~~~
