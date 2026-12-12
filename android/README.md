# TomOne 伴侣 · Android 1.2.6

这个工程基于量产客户端 1.2.6，支持扫码与手动配对、表情、音效、复读、照片与视频投屏、设备设置及应用固件更新。两个构建共用一份功能代码，版本号均为 `126`。

**可以直接下载[TomOne 社区版 APK](../downloads/TomOne-1.2.6-oss.apk)。** 这是从本目录源码构建的已签名 debug 包，包名 `com.tomone.companion.oss`、版本 `1.2.6-oss`，无需自行编译。SHA-256 见[发布清单](../downloads/manifest.json)。本次使用 JDK 17、Gradle 8.10.2 和 SDK 35 构建并核对签名与包名，尚未安装到实机；自行构建仍可用下方 8.11.1 环境。

| 构建 | 名称与图标 | 应用 ID | 版本 | 用途 |
| --- | --- | --- | --- | --- |
| `debug` | TomOne 社区版 · 双色双屏 | `com.tomone.companion.oss` | `1.2.6-oss` | 本机调试，可与量产客户端并存 |
| `release` | TomOne 伴侣 · 霓虹猫眼 | `com.tomone.companion` | `1.2.6` | 使用量产应用标识，默认输出未签名 APK |

**手机已装量产版时，优先使用 debug 构建。** 两个应用各自保存配对和偏好设置，打开「设置」可以核对客户端名称和版本。连接状态旁显示的是机身固件版本。公开源码移除了本地设备地址示例，关闭了 Android 自动备份，投屏通知的操作名称会跟随应用 ID。

## 开发环境

| 项目 | 要求 |
| --- | --- |
| Android 系统 | Android 8.0（API 26）及以上 |
| 编译环境 | JDK 17、[Gradle 8.11.1](https://gradle.org/releases/)、Android SDK Platform 35、Build Tools 34.0.0 与 35.0.0 |
| 构建插件 | Android Gradle Plugin 8.7.3、Kotlin 与 Compose 编译插件 2.0.21 |

## 构建

1. 安装上表环境。Gradle 请从官方发布页选择 8.11.1 的二进制包，[核对校验值](https://gradle.org/release-checksums/)后解压，把其 `bin` 目录加入 `PATH`。本目录不附带 Gradle Wrapper 二进制文件。
2. 用 Android Studio 的 SDK 管理器安装所需 SDK。将 `JAVA_HOME` 指向 JDK 17，将 `ANDROID_HOME` 指向本机 SDK。也可在本目录的 `local.properties` 用 `sdk.dir` 指定 SDK 位置，勿提交此文件。
3. 在仓库根目录执行以下命令。第一次构建需下载依赖，已有完整依赖缓存时可给 Gradle 添加 `--offline`。

```sh
cd android
gradle --version
gradle :app:assembleDebug
```

调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。安装后从手机应用列表打开「TomOne 社区版」。如果提示覆盖，请先取消，核对已安装的应用名称、版本和所选 APK。调试签名通常随编译环境而异，其他电脑生成的同包名调试包可能无法直接更新。卸载会清除该应用保存的配对和设置。

## 连接实机

- 将手机与设备连到同一可信局域网。点应用顶部的连接入口，选择「扫码一键配对」，按提示允许相机访问。对设备说「显示配对码」后扫描左眼二维码，也可填写机身显示的 IP 和配对码。
- 顶部显示「TomOne 可控制」后，再试表情或投屏。首次可用影院页的 6 秒测试。请只使用自己有权播放的媒体。在线来源的可用性受第三方服务影响。
- 两个应用都能处理配对链接和媒体分享。为避免打开另一个客户端，优先在目标应用内扫码。分享媒体时选对应的投屏入口。
- 局域网设备服务使用明文 HTTP。配对和草稿信息由应用保存在本机。连接第三方视频服务时会向相应站点发起请求。请勿把配对码、含码二维码或含用户数据的日志放入公开问题报告。

## 发布与依赖

在 `android/` 中执行 `gradle :app:assembleRelease` 生成 `app/build/outputs/apk/release/app-release-unsigned.apk`。这个文件不能直接安装。仓库不含量产签名和签名配置。自行签名的 release 与已装量产版包名相同，签名不匹配时无法覆盖安装，也无法作为第二个应用并存。若要独立分发，请在 [app/build.gradle.kts](app/build.gradle.kts) 中为自己的版本选择独立的 `applicationId`，使用自己的签名并在仓库外妥善保存。

源码依赖版本见 [app/build.gradle.kts](app/build.gradle.kts) 和 [build.gradle.kts](build.gradle.kts)。以下是直接依赖的来源和许可摘要，依据所列版本的 Maven POM 整理。

| 组件 | 用途 | 来源及许可 |
| --- | --- | --- |
| AndroidX Core、Lifecycle、Activity、ExifInterface、Compose BOM 2024.12.01、Material 3 | 界面、生命周期、图片方向 | [Google Maven](https://maven.google.com/)，Apache-2.0 |
| CameraX 1.4.1 | 扫码预览与图像分析 | [camera-core POM](https://dl.google.com/dl/android/maven2/androidx/camera/camera-core/1.4.1/camera-core-1.4.1.pom)，Apache-2.0，含 libyuv 的 BSD 许可声明 |
| kotlinx.coroutines 1.9.0 | 异步操作 | [Maven Central](https://central.sonatype.com/artifact/org.jetbrains.kotlinx/kotlinx-coroutines-android/1.9.0)，Apache-2.0 |
| ZXing Core 3.5.3 | 二维码识别和生成 | [ZXing 许可](https://github.com/zxing/zxing/blob/zxing-3.5.3/LICENSE)，Apache-2.0 |

发布 APK 前可运行 `gradle :app:dependencies --configuration releaseRuntimeClasspath` 核对最终依赖树，并随分发件附上对应许可与声明，含 [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) 和 [libyuv 的 BSD 许可](https://chromium.googlesource.com/libyuv/libyuv/+/refs/heads/main/LICENSE)。以上摘要未覆盖全部传递依赖。
