# 第三方依赖

项目自身尚未指定对外开源许可证。发布前由团队决定。下表记录直接依赖，分发时还需核对相应版本的完整传递依赖和通知文件。

| 依赖或工具 | 版本 | 用途 | 许可 |
|---|---|---|---|
| [Vosk Android](https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/0.3.75/) | 0.3.75 | 本机语音识别 | Apache License 2.0 |
| [Vosk 中文小模型](https://alphacephei.com/vosk/models) | small-cn-0.22 | 普通话离线听写 | Apache License 2.0 |
| [JNA Android](https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.18.1/) | 5.18.1 | Vosk 原生库调用 | 选用 Apache License 2.0 |
| [AndroidX ExifInterface](https://developer.android.com/jetpack/androidx/releases/exifinterface) | 1.4.2 | 校正照片方向 | Apache License 2.0 |
| AndroidX Room | 2.6.1 | Android 存储及编译器 | Apache License 2.0 |
| [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) | 2.0.27.0 | 手机本地提取文字，未启用 Bouncy Castle 加密文档依赖 | Apache License 2.0 |
| [Robolectric](https://github.com/robolectric/robolectric) | 4.15.1 | Android JVM 测试，不随 APK 交付 | MIT |
| Gson | 2.11.0 | JSON | Apache License 2.0 |
| JUnit | 4.13.2 | 仅 JVM 测试 | Eclipse Public License 1.0 |
| Hamcrest | JUnit 引入 | 仅测试断言 | BSD 3-Clause |
| Gradle wrapper | 8.13 | 标准启动器及 wrapper jar | Apache License 2.0 |
| Android Gradle Plugin | 8.13.0 | Android 构建 | Apache License 2.0 |

参考 [AndroidX 许可](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/LICENSE.txt)、[Gson 许可](https://github.com/google/gson/blob/gson-parent-2.11.0/LICENSE)、[JUnit 许可](https://github.com/junit-team/junit4/blob/r4.13.2/LICENSE-junit.txt)、[Gradle 许可](https://github.com/gradle/gradle/blob/v8.13.0/LICENSE)。

Java、C 与 JNI 业务源码由本轮新建。未引入 PSI、PQC、QQ 非官方客户端、地图或天气 SDK。Ed25519、AES-GCM、TLS 和 Keystore 均使用平台实现。

QQ Webhook 兼容行为依据现有官方资料。验签测试使用官方文档中的公开样例密钥与签名，其他测试密钥、账号和通知均为合成数据，无法用于真实平台。

天气由 [Open-Meteo](https://open-meteo.com/) 提供，预报数据遵照 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)，地名资料来自 [GeoNames](https://www.geonames.org/)。本应用将逐小时数据转化为可用时段判断并显示来源，商业部署前请核对[服务条款与用量](https://open-meteo.com/en/terms)。默认使用 Vosk 离线语音，可在设置中选择系统识别。地图和文件选择由系统或其他应用提供。语音资源的许可文本在 app/src/main/assets/licenses 目录。
