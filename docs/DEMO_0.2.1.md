# UniPilot 0.2.1 演示版

此包已按本人要求内置阿里云 Token Plan 的演示凭据，默认模型 qwen3.8-flash。应用名为“UniPilot 演示”，包名 cn.unipilot.app.demo，可与普通 UniPilot 并存，日程数据各自保存。

下载 [演示版安装包](../dist/UniPilot-0.2.1-demo.apk)。Android 8.0 及以上可安装，无需输入 API 地址、模型名或密钥。密钥可以从安装包中提取，请仅在本人演示设备使用，撤销密钥后该包的云模型功能将不可用。

打开“助手”，输入或语音转写“明晚跑步半小时”，点击“AI 帮我理解”。确认要发给模型的片段后发送。返回的时长和追问进入草稿，完整日程仍保留在本机。补齐城市后可以查天气，再核对计划、确认入日程并授予通知权限。语音识别由手机系统提供。

本轮已使用给定凭据读取可用模型，并对合成文本进行了真实 Chat Completions 请求。响应回放见 [接口验证记录](validation/demo-0.2.1-live.json)，其中没有密钥。未知截止值为 null、单个重复步骤等模型输出现已兼容处理。真机识别、锁屏通知仍需安装后观察。

演示配置只位于本机 .local/demo-assets/demo-provider.json，由 demo 构建装入 assets。此目录已加入 .gitignore。普通 debug 与 release 构建不包含此文件。设置里可以填写新的接口配置覆盖默认值，也可以清除配置来停止使用预置凭据。

~~~bash
./gradlew :app:testDemoUnitTest :app:assembleDemo :app:lintDemo --offline
~~~

构建输出为 app/build/outputs/apk/demo/app-demo.apk。本机尚未检测到已连接手机，本次不包含真机实测结论。

演示版与普通 debug 分别通过 19 项应用测试，演示版 lint 未报告问题。测试明细见 [构建记录](validation/demo-0.2.1-build.json)。
