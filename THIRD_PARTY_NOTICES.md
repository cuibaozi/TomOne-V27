# Third-party notices · 组件与素材来源

The root MIT license covers original TomOne V27 contributions that the project can license. Existing notices and licenses remain in force for their respective components. No permission to redistribute a third-party product, firmware image, trademark, voice model or character is implied.

## 随仓库提供

| 组件 | 来源与范围 | 许可记录 |
| --- | --- | --- |
| 小智 ESP32 | 基于 [78/xiaozhi-esp32](https://github.com/78/xiaozhi-esp32/tree/64fce182127080bcb7854c13206dc37a60ccd217) 的本地开发分支。精简为 V27 板型，包含定制的应用、音频、控制和配置代码 | [上游 MIT 原文](firmware/LICENSE) |
| 配网组件 | [78/esp-wifi-connect](https://github.com/78/esp-wifi-connect/tree/2b7f8926f3e357a5a52ad5cc95f39669710d63c7) 4.0.0，保留项目的本地适配 | [组件 MIT 原文](firmware/components/esp-wifi-connect/LICENSE) |
| QR Code generator | [Project Nayuki](https://www.nayuki.io/page/qr-code-generator-library) 的 C 实现 | MIT，见 [qrcodegen.c](firmware/main/boards/talking-tom-v27/third_party/qrcodegen/qrcodegen.c) 与 [qrcodegen.h](firmware/main/boards/talking-tom-v27/third_party/qrcodegen/qrcodegen.h) 文件头 |
| gifdec | 小智显示组件所含 GIF 解码器 | [随附声明](firmware/main/display/lvgl_display/gif/LICENSE.txt) |
| 配网及系统提示音 | `firmware/main/assets/` 内通用、简体中文和英文共 37 个 OGG 文件，已逐个与上述小智基线提交的文件核对 | 随小智源码树保留上游许可，未引入玩具原厂音效或角色配音 |

天气、星光双屏数据及预览由[本项目脚本](assets/README.md)生成。板级信号图按源码绘制。[互动素材生成器](assets/effects/README.md)使用本机依赖，未打包外部字体或媒体编码器。

[松翰端](sonix/README.md)包含自研扩展源码、离线构建与封包逻辑，以及单独列出的 [V27 原厂参考底包](sonix/base/README.md)和[基于该底包的 TOMX 合并镜像、升级与恢复包](downloads/README.md)。原始 2 MiB 文件来自项目维护者保存的 XT25F16B 备份，按原字节提供用于匹配版本的构建与核对。原厂程序和数据不属于本项目原创代码的 MIT 授权范围，提供文件不改变第三方内容的许可。厂商 SDK、其他个人设备备份和自备媒体不随仓库提供。

[维护版与完整版下载](downloads/README.md)包含 ESP-IDF 及其依赖的构建产物，[ESP-IDF 许可](downloads/licenses/ESP-IDF-LICENSE.txt)随附。维护版复用上述配网组件，不包含唤醒模型；完整版资源包含 ESP-SR 模型，保留[ESPRESSIF ESP-SR 许可](downloads/licenses/ESPRESSIF-ESP-SR-LICENSE.txt)，适用于该许可限定的 Espressif 产品。社区 Android APK 使用[安卓说明](android/README.md)列出的依赖，Apache-2.0 正文随 ESP-IDF 许可文件提供，CameraX 所含 libyuv 的[BSD 许可](downloads/licenses/libyuv-LICENSE.txt)另附。签名私钥不包含在公开文件中。

[支持作者](docs/support.md)使用作者提供的微信收款图，仅用于自愿打赏。该图片、其中的头像、品牌标识和收款标识不属于代码的 MIT 授权范围。

## 互动素材的来源

- [六哥专属彩蛋](assets/est666/README.md)中的 `EST666.savi` 和 `EST666-01.mot` 为项目作者提供的原创灯牌与动作原件。公开成品与可复现的生成脚本分开标注。
- [可选眼球贴图渲染器](assets/effects/external_eyes.py)使用本机准备的图案。量产参考贴图来自 Adafruit Industries 的 [M4_Eyes](https://github.com/adafruit/Adafruit_Learning_System_Guides/tree/0a88559d70666618b061346cfd69b7498d74031c/M4_Eyes/eyes)，参见[上游说明](https://github.com/adafruit/Adafruit_Learning_System_Guides/blob/main/M4_Eyes/README.md)和[仓库许可](https://github.com/adafruit/Adafruit_Learning_System_Guides/blob/main/LICENSE)。本仓库未打包上游 BMP 文件。
- 视频转换与语音处理由本人在本地准备输入。请遵循所用图片、音轨、视频、字体和语音服务的适用条件。项目使用系统安装的 [FFmpeg](https://ffmpeg.org/)，未随源码分发可执行文件。

## 构建时取得的依赖

- ESP-IDF、ESP-SR、语音模型、字体、LVGL 和其他组件由构建环境提供或解析。[组件清单](firmware/main/idf_component.yml)与[锁文件](firmware/dependencies.lock)记录依赖来源。此仓库不打包下载缓存。再分发构建产物前须单独核对所用组件、字体和模型的许可范围。
- Android 构建需要 JDK、Gradle、Android SDK、AndroidX、CameraX、Kotlin、ZXing 等。参阅[版本、直接依赖和许可摘要](android/README.md)，并在发布 APK 前复核传递依赖与原生库声明。
- 像素生成脚本使用 [NumPy](https://numpy.org/doc/stable/license.html) 和 [Pillow](https://pillow.readthedocs.io/en/stable/about.html#license)。本仓库未内置这两个软件包。

## 外部服务

小智服务、语音模型提供方、IP 定位服务和 [Open-Meteo](https://open-meteo.com/) 各自有使用条款。服务使用权不随代码许可一并授予。部署或展示天气数据时请核对相应的数据来源、署名和使用条件。查看[网络与个人信息](docs/privacy.md)。
