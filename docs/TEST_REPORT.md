# UniPilot 0.1.0 验证记录

2026 年 12 月 14 日，Linux x86_64，OpenJDK 17，Gradle 8.13，Android SDK 36。

本记录区分源码与桌面验证、平台实联和真实使用。构建成功并不代表手机已收到提醒。以下测试使用公开向量和合成资料，没有读取私人聊天或调用真实 QQ / 模型账号。

## 已完成

| 检查 | 结果 | 验证边界 |
|---|---|---|
| Android debug APK | 构建成功 | minSdk 26，target / compile SDK 36，尚未安装真机 |
| Android lint | 0 错误，0 警告 | 静态检查，不能替代设备权限与后台行为测试 |
| 核心 JVM 测试 | 31 项通过 | 排程、旧版本、剩余工时、解析、证据、模型响应、候选集合 |
| QQ 网关 JVM 测试 | 22 项通过 | 官方签名向量、校验 token 格式、绑定、去重、过期、删除、恢复、回环 HTTP |
| C / JNI 路径 | 核心 31 项通过 | 显式设置本机库路径，断言确实加载 native 库 |
| 默认 Java 回退 | 核心 31 项通过 | 未设置 native 路径，断言使用 Java 后端 |
| C 本地正确性 | 6400 组大小与随机数据案例通过 | 1 至 64 个字、结果及原位计算对照，仅公开候选 |
| C 内存检查 | AddressSanitizer / UndefinedBehaviorSanitizer / LeakSanitizer 通过 | 本机 x86_64。沙箱 ptrace 与 LeakSanitizer 冲突，改在获准的沙箱外运行 |

独立 Java 测试共 53 项，核心的两种执行模式没有重复计作独立测试。详细 suite 数据在 docs/validation 内。native 模式以 core-native.json 为准，默认回退以 core-java.json 为准。

Java 编译仍提示使用了兼容旧系统的已弃用 API，Gradle 8 也有未来版本弃用提示。本轮没有隐藏 lint 问题或降低检查级别。

## 重要案例

- 例会从 19:00 改到 18:00，步行 20 分钟、提前 10 分钟，应在 17:30 出发。
- 写作保留 90 分钟，再补 30 分钟，课程不动。拒绝补排时保留冲突，不自动修改工作块。
- 用户报告还需 60 分钟，已有未来时段 30 分钟，总可用 45 分钟，应提示缺 15 分钟。
- 重复确认、时间跨过出发时刻、旧提醒回调、取消一次而保留下一场均有测试。
- 缺少原始时刻的“明天”和模型猜出的年份不能直接进入已确认安排。虚构原句、逆序时间、额外工具指令和无效 JSON 被拒绝或忽略。
- 网关先持久化再回应，手机保存后确认领取。回环 HTTP 测试覆盖配对、签名消息、领取、删除和重投。
- 绑定需 QQ 和手机双端确认。五次错误码、跨账号读取、解绑后继承旧消息、未绑定原文和 24 小时清理均有验证。
- 模型配置在授权页创建不可变快照。请求代码不附带本地课表，真实网络请求字段仍需联调抓取核对。

## 未完成的验证

| 项目 | 当前情况 |
|---|---|
| 真机安装与通知 | ADB 检查没有连接中的设备，没有实际显示或本人看到的证据 |
| OEM 后台、拒权、重启、强制停止 | 已有对应实现与验收手册，仍待设备实测 |
| Android Keystore 与 Room 运行 | 编译及静态检查通过，没有真机运行记录 |
| QQ 实际资格与回调 | 未配置真实凭据和公网 HTTPS，没有平台实收证据 |
| 模型实联与准确率 | 未配置真实服务，没有实际推理结果 |
| Android NDK / ARM64 / NEON | NDK 未装，本轮未编译 Android native 版本，也未测 ARM 性能 |
| 两方 PSI / PQC | 未实现。当前 C 位图求交不能当作任何保密或后量子协议 |
| 学生试用与收益 | 尚无参与者、使用时长、节省时间或获奖概率结果 |

## 复现

普通构建与检查可用根目录 README 中的 Gradle 命令。C / JNI 复现按 README 的 CMake 和 verifyNative 命令执行。

C 的内存检查使用下面的本机命令，未使用手机或平台凭据。

~~~bash
gcc -std=c11 -Wall -Wextra -Werror -fsanitize=address,undefined -fno-omit-frame-pointer -I native/include native/src/public_match.c native/tests/test_public_match.c -o native/build/test_public_match_sanitized
native/build/test_public_match_sanitized
~~~

Android 的下一轮验收应按现有《UniPilot 试用与验收手册》逐条记录设备、权限、原文来源及用户观察，不用回放或桌面测试填写真机通过。
