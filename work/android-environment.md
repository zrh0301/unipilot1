# Android 本机开发环境只读核查

核查日期：2026-12-03（Asia/Shanghai）。未启动 IDE、未启动 adb 服务、未安装或更新组件、未接受许可证。这里只证明已安装文件和版本存在，不证明工程已经能够构建或运行。

## 实测环境

| 项目 | 结果 | 依据与含义 |
|---|---|---|
| Android Studio | `/snap/android-studio/current` → revision 254；build `AI-262.10968.63.2622.17032966`；product-info 的 dataDirectoryName 为 `AndroidStudio2026.2.2` | 当前安装的 product-info.json/build.txt。旧配置目录 `AndroidStudio2026.1.1` 不能代表当前安装版本 |
| IDE 内置 JBR | `25.0.4.1` | `/snap/android-studio/current/jbr/release`；IDE运行JDK与Gradle构建JDK应分别配置 |
| 系统 Java | OpenJDK `17.0.21.1`；同时存在 `/usr/lib/jvm/java-21-openjdk-amd64` | `java -version` 与目录清单。后者仅确认安装目录存在，未执行其版本命令 |
| Android SDK | `/home/zrheng/Android/Sdk` | 有实际SDK组件 |
| SDK platforms | `android-36`、`android-36.1` | 分别 platform revision 2、1；建议首版选择兼容且明确的整数平台36，最终随所选AGP核实 |
| Build Tools | `35.0.0`、`36.0.0`、`36.1.0`、`37.0.0` | 不要仅因装了最高版本就强行选它；由兼容AGP配置决定 |
| Platform Tools | `37.0.0` | SDK内 `adb version`：ADB 1.0.41 / 37.0.0-14910828；只打印版本，不连接设备 |
| Emulator | `36.6.11` | 模拟器二进制存在 |
| 系统镜像与AVD | SDK下无system-images；默认 `~/.android/avd` 为空 | 尚不能据此直接启动一个现成虚拟设备；可选真机，连接状态未核查 |
| NDK | 当前SDK下无 `ndk` 或 `ndk-bundle` | C/JNI交叉编译的主要缺项；未声称全机任何目录都绝无NDK |
| SDK CMake | 当前SDK下未安装；系统CMake `3.28.3` 存在 | 建议随NDK安装并锁定受支持的SDK CMake。系统CMake可在明确配置路径后使用，但不代替NDK工具链 |
| Command-line Tools | SDK下不存在；PATH无sdkmanager | 可使用IDE的SDK Manager管理组件；后续若需命令行复现，应安装该组件 |
| Gradle | PATH无独立gradle；wrapper缓存有 `8.13`、`9.3.0`、`9.4.1` | 不需要全局gradle；新项目应提交Gradle Wrapper并锁版本，缓存目录不等于当前项目已配置 |
| 环境变量 | ANDROID_HOME / ANDROID_SDK_ROOT / JAVA_HOME未设置 | Android Studio可使用本身配置，项目也可通过local.properties定位SDK，不能据此判断无法构建 |
| 当前工程 | 工作区仅有 `UniPilot_工程实施说明_发给开发者.md`（不含工作研究笔记） | 尚无app、Gradle Wrapper、CMakeLists、JNI源文件，也无可运行APK |
| 父目录说明 | 本次检查的 `/AGENTS.md`、`/home/AGENTS.md`、`/home/zrheng/AGENTS.md`、`/home/zrheng/Documents/AGENTS.md` 和工作区AGENTS.md均不存在 | 无额外仓库指令 |

## 推荐开发结构

- App业务与界面采用 **Java + XML布局 + ViewBinding + AndroidX ViewModel/LiveData + Room + WorkManager**。不把要求Kotlin的Jetpack Compose列为默认UI；Room使用Java annotationProcessor等兼容配置。网络与模型工具通过Java接口适配，后台计算用ExecutorService/WorkManager，避免阻塞主线程。
- C密码核心通过 **Android NDK + CMake + JNI** 集成到App。Java负责用户授权、Agent编排、持久化、网络与系统API；C负责选定协议所需的密码计算。这里的“密码学后端”可以是手机本地native库，无须为了C另建网络服务。
- 第一目标ABI选 **arm64-v8a**，以实际演示真机为准；为本机x86_64模拟器准备 `x86_64` 构建。只有明确需要旧32位手机时再加 `armeabi-v7a`。各ABI都要跑正确性与互操作测试，不能只在桌面编译成功。
- ARM64上的SIMD工作应围绕NEON/Advanced SIMD，现有x86 AVX2成果不能直接当作手机优化结果。不要默认SVE在普通手机可用。先做标量基线、现有优化库基线、JNI包含在内的完整协议测量，之后再选热点优化。
- JNI宜传有界的批量数据和会话句柄；检查数组长度、会话生命周期、并发和异常，避免大量细粒度跨语言调用。密钥与原始日程不写日志；正确清理不再使用的敏感缓冲。C语言和SIMD本身并不保证恒定时间或内存安全。
- 已有PSI库若依赖C++，需要真实承认依赖或选择其他协议实现；可以用C ABI包裹，不能把C++实现包装后称为纯C实现。仅重写语言不是30天工期内应承担的主要创新工作。
- Android Keystore用于平台允许的设备密钥保护/封装；不要宣称任意C库内部临时秘密都能直接留在硬件Keystore内完成计算。

## 开工门槛

1. 创建Java/XML最小工程，锁定相互兼容的Android Gradle Plugin、Gradle Wrapper、构建JDK、compileSdk、NDK与CMake版本；不要把IDE的JBR25未经核查直接套给旧Gradle。
2. 用SDK Manager补NDK及所需CMake；按需补Command-line Tools与系统镜像。安装尚未执行，最终版本在首次成功构建后记录。
3. 先构建只有一个JNI C函数的arm64-v8a APK，在实际手机调用并检查返回值；再加选定密码协议和测试向量。
4. 记录首个干净构建命令、依赖版本和真机型号/Android版本，验收通知、日历、精确闹钟授权与后台行为。模拟器不能替代所有厂商后台限制的真机验证。
5. 当前尚未验证：联网下载依赖、AGP/Gradle/JDK具体组合、APK构建、设备连接、NDK编译、PSI库移植或SIMD性能。
