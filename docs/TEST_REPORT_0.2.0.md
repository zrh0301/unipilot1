# UniPilot 0.2.0 验证记录

2026 年 12 月 16 日。应用 cn.unipilot.app，versionCode 3。环境为 Linux x86_64、OpenJDK 17、Android SDK 36、Gradle 8.13。

共 109 个独立测试通过，失败、错误及跳过均为零。Android lint 未报告问题。[测试套件明细](validation/unipilot-0.2.0.json)来自构建生成的 JUnit XML。历史结果见 [0.1.0 记录](TEST_REPORT.md)。

| 范围 | 数量 | 覆盖内容 |
|---|---:|---|
| 核心 | 71 | 中文时间、追问、课程、任务拆分、多节点选择、个人候选时段、天气判断、已有更正与撤销 |
| QQ 网关 | 22 | 使用合成私聊和回环 HTTP 的配对、验签、去重、确认删除、过期及解绑 |
| Android | 16 | Robolectric SDK 34 下的 Activity、Room、通知权限、语音返回、雨天、课程导入、旧消息、明确确认、过期预览及文件提取 |

[调试版 APK](../dist/UniPilot-0.2.0-debug.apk) 已通过 Android SDK apksigner v2 校验。minSdk 26，targetSdk 36。安装包 SHA-256 为 `0a7055ffd69c5d0f68371b79f3547710057c35af179b49d1dac34a8a1a1ac38c`。可在 dist 目录运行 `sha256sum -c SHA256SUMS` 同时核验旧版交付物。

## 核心验证结果

- 语音入口发起中文系统识别，接收合成转写并追问时长。草稿和预览没有生成提醒。用户确认 15:00 的学习任务并指定提前 15 分钟后，只保留 14:45 的提醒，完成后移除。
- 课程占用 14:00 至 15:00 时，90 分钟实验拆为三步，安排在 15:00 至 16:30。一次撤销移除全部步骤和对应提醒，保留课程。
- 合成天气中，19:00 有降水，20:00 至 20:30 有课，助手选到 20:30 跑步。没有完整预报、所有时段湿滑、预报过期时均不自动提交。提醒前天气复查超时会显示提示，已经确认的通知仍然提交。
- 真实生成的文本 PDF 能提取，空白 PDF 需要用户补充，DOCX 保留正文段落。ICS 单次事件处理 UTC 和上海时区，重复与周期记录跳过。
- 合成 QQ 私聊通过回环网关进入手机确认流程。例会改期让提醒从 18:40 变为 17:30。选择只更新活动时仍能看到 30 分钟写作缺口，选择补排并撤销时恢复旧时间。点开通知不会自动记成本人确认。
- 使用公开城市名“北京”测试了 Open-Meteo 城市查询，用公开示例坐标核对了逐小时降水量、概率、天气代码和 UTC+8 时区。以上联网检查由开发机完成。Android 测试使用确定的天气样本。

## 运行条件和未测范围

- Android 测试以临时 AES 密钥替代硬件密钥源，执行真实 AES-GCM、Room 和应用逻辑。系统语音、闹钟与通知管理器使用模拟环境。ADB 未发现已连接设备。真机识别、硬件密钥、锁屏送达、重启恢复、厂商省电策略和地图应用跳转仍待实测。
- 未用真实 QQ 账号或云模型账号发起调用，未使用聊天中披露的密钥。Token Plan 可在支持的 OpenClaw 工具上手动交接片段，尚未进行外部工具实联。内置分类器及规则没有真实用户准确率数据。
- 未验证复杂课表、扫描 OCR、跨设备、多人 PSI 或后量子密码。调试包不含 Android native 库。构建保留部分 Android 兼容 API 与 Gradle 弃用提示，Robolectric 的日志中可见 Invalid ID 0x00000000 提示，未出现失败断言。
- 下一步按[试用步骤](STUDY_ASSISTANT.md)和项目内《UniPilot 试用与验收手册》记录实际设备测试。先用合成日程观察通知权限、锁屏、重启和取消，再考虑真实资料。

## 复现

~~~bash
./gradlew :core:test :gateway:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain --max-workers=3
~~~

首次运行要解析 Gradle 依赖并下载 Robolectric 对应 Android 框架。依赖已缓存时可以追加 --offline。
